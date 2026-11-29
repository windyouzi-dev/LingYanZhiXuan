#include <Arduino.h>
#include <string.h>

/* ===========================================================================
   第一部分：配置区
   =========================================================================== */

/* ---------- WiFi / MQTT 上云（方案D：无视距离远程看检测数据） ----------
   开 MQTT_ENABLE=1 后：检测结果 + 卡料报警实时发布到 broker，手机/网页/App
   订阅即可远程查看，不受距离限制。
    公共 broker.emqx.io 跑通
   设备云，支持数据看板 + MQTT）。 */
#define MQTT_ENABLE       1
#define WIFI_SSID         "大柚子"      /* WiFi 名 *//*2.4G手机热点*/
#define WIFI_PASSWORD     "1234567890"  /* WiFi 密码 */
#define MQTT_HOST         "broker.emqx.io"/*EQX映云科技提供的公共匿名测试服务器*/
#define MQTT_PORT         1883              /*MQTT标准明文端口，    8883是TLS加密（可以使用华为云的文件加密）*/
#define MQTT_CLIENT_ID    "LingYanS3"   //连上中转站后的身份识别18.19.20
#define MQTT_USER         ""            //帐号  这帐号和密码都是给私有云用的，公共的留空
#define MQTT_PASS         ""            //密码
#define MQTT_TOPIC_RESULT "lingyan/result"      /* 检测结果 */
#define MQTT_TOPIC_ALARM  "lingyan/alarm"       /* 卡料报警 */
#define MQTT_TOPIC_STATUS "lingyan/status"      /* 心跳/设备状态 */

/* ---------- 引脚 ---------- */
#define PUSH1_PIN     1     /* 推杆1（5V的四路继电器控制） */
#define PUSH2_PIN     2     /* 推杆2 */
#define IR1_PIN       3     /* 红外1，NPN常开，挡光物理引脚拉低 */
#define IR2_PIN       4     /* 红外2，NPN常开，挡光物理引脚拉低 */
#define LED_PIN       5     /* 心跳灯 低电平点亮*/
#define RX_IND_PIN    6     /* 串口接收指示灯，收到一行闪一下 低电平点亮*/
#define BUZZER_PIN    7     /* 蜂鸣器（S8050 三极管驱动） */

/* 三路落料压电：BOX1/2/3，高电平有效（震动出高）*/
#define N_PZ          3     /*压电传感器引脚数量   （PieZo）*/
static const uint8_t PZ_PIN[N_PZ] = {12, 13, 14};//压电传感器的引脚

/* ---------- 传送带控制：按钮 + CONV_TX 串口（板子丝印，真实GPIO=丝印-1） ---------- */
#define KEY_STOP_PIN   9    /* 急停按钮，内部上拉，按下接地 */
#define KEY_FWD_PIN    10   /* 前进按钮 */
#define KEY_REV_PIN    11   /* 后退按钮 */
#define CONV_TX_PIN    8    /* UART1_TX → 传送带驱动板  esp32板子向传送带发送串口信息 */

/* ---------- 行为配置 ---------- */
#define N_PUSH 2    //推杆数量，暂定两个吧
static const uint8_t PUSH_PIN[N_PUSH] = { PUSH1_PIN, PUSH2_PIN };//只在本文件使用，不能被外部引用。且不能修改
#define RELAY_ACTIVE_LOW 0     /* 1 = 低电平触发（写低吸合）；0 = 高电平触发（写高吸合） */
#define IR_FIRE_DELAY_MS 2000  /* 红外（InfraRed）触发后推继电器的延时时间， */
#define PULSE_MS         1000  /* 推杆通电时长（继电器吸合时间） */
//压电
#define PZ_COOLDOWN_MS   300    /* 压电两次计数最小间隔，防一次撞击反弹重复计数 */
//推杆与队列

#define VERDICT_TIMEOUT_MS 30000   /* 视觉识别结果判定过期时间，调试期临时 30 秒，配合减速带的速度 */
#define LINE_BUF           40       /*串口行的字符长度,防止溢出重启，#M10_f_x,OK,12.94  17 字符够用*/
#define VQ_SIZE            8        /*视觉判定队列长度，由于用了yolo识别，基本不会一下子跳很多，OpenCV的二值化的判断倒是有这个问题*/
#define Pick_Size          0        //挑选尺寸（1）质量（0）
/* 串口收指示灯亮多久：15 × 10ms = 150ms */
#define RX_LED_TICKS       15   //15个软件节拍（由于是轮询，会被软件延时中断）
//缺陷类型
#define DT_OK       0
#define DT_OTHER    5

#define SELF_TEST           0   /* 1 = 开机自检：每路推杆依次点动 + 蜂鸣器响一声 */
#define PZ_IR_debug         0   // 压电/红外原始电平调试。开=1 会在每次电平跳变时打印，
                        // 视觉程序独占串口且不读回传时，会把 ESP32 的 USB CDC 发送缓冲堵满，
                        // 导致 printf 阻塞→主循环停转→上位机 ser.write() 卡死。调试用 IDE 监视器时可开。
#define Serial_Rx_Test      0   //串口接收测试，开=1 会在每次收到一行时打印，（串口回显）
                        /* ===========================================================================
   第二部分：全局变量
   =========================================================================== */

/* 红外消抖：稳定状态 + 滤波计数器 NPN常开型 开漏输出、配合 ESP32 上拉输入、低电平有效，软件做极性反转*/
static          uint8_t ir1_filter = 0;   /* 红外1 消抖计数器（可信度） */
static volatile uint8_t ir1_stable = 0;   /* 会经常改变，必须经常去寄存器查看不能偷懒，红外1 消抖后的稳定状态：1=挡光 */
static          uint8_t ir2_filter = 0;   /* 红外2 消抖计数器 */
static volatile uint8_t ir2_stable = 0;   /* 红外2 消抖后的稳定状态：1=挡光 */


/* 压电敲击（落料计数）：DO 高电平有效，30ms 消抖 */
/* 三路落料压电：高电平有效 */
static          uint8_t  pz_filter[N_PZ] = {0,0,0};   /*可信度，大于3️会标志位置一*/
static volatile uint8_t  pz_stable[N_PZ] = {0,0,0};   /* 消抖后的落料标志位 */
static volatile uint32_t pz_count[N_PZ]  = {0,0,0};   /* 各路累计落料次数，会同步比较时间，防止连续计数 */
static uint8_t  pz_last[N_PZ]     = {0,0,0};    //上一次的稳定状态的标志
static uint32_t pz_last_tick[N_PZ] = {0,0,0};   //上一次的计数的时刻，10ms节拍数

/* 传送带按钮消抖：按键仍然按照逻辑，按下触发置一 */
static uint8_t key_stop_filter=0, key_fwd_filter=0, key_rev_filter=0;//同上
static uint8_t key_stop_stable=0, key_fwd_stable=0, key_rev_stable=0;
static uint8_t key_stop_last=0,  key_fwd_last=0,  key_rev_last=0;

/* 10ms 节拍相关 */

static volatile uint32_t tick_10ms_count  = 0;   /* 当前10ms 节拍计数 */

static          uint32_t heartbeat_count  = 0;   /* 心跳灯计数器，数到 50 翻转 */
static volatile uint32_t rx_led_countdown = 0;   /* 收指示灯倒计时，减到 0 熄灭 */

/* 串口行缓冲 */
static          char    rx_buffer[LINE_BUF];     /* 攒字节用 */
static volatile uint8_t rx_length = 0;           /* 当前攒了多少字节 */
static volatile char    received_line[LINE_BUF]; /* 完整一行 */
static volatile uint8_t line_ready = 0;          /* 1 = 收到一整行，等主循环处理 标志位*/

/* 解析后的协议字段 */
//#M10_f_x,OK,12.94
static char    parsed_label[16] = {0};   /* 类别标签：M8_f / M10_f / P_R / P_B ... */
static uint8_t parsed_ok     = 0;       /* 1=OK，0=NG */
static uint8_t parsed_defect = DT_OK;   /* Defect Type 缺陷类型 ,为细分缺陷类型的预留接口，现在暂时留着*/
static char    parsed_mm[16] = {0};     /* 对边距 mm 文本 */

/* 每个推杆一个结果队列 */
typedef struct {
    char     label[16];
    uint8_t  ok;
    uint8_t  dtype;
    uint32_t tick;          /* 入队时的 10ms 节拍 ，用来作为过期判断*/
} Verdict;//一条结果

typedef struct {
    Verdict  q[VQ_SIZE];//这种类型的数组队列
    uint8_t  head;//下一个的写的位置
    uint8_t  tail;//.......读。。。。
} VQueue;//结果的环形队列

static VQueue verdict_queues[N_PUSH];   /* [0]=推杆1队列；[1]=推杆2队列 */

/* 红外边沿检测：上一次的稳定状态 */
static uint8_t ir1_last = 0;
static uint8_t ir2_last = 0;

/* 推杆非阻塞状态 */
static uint8_t  push_active[N_PUSH]   = {0};   /* 推杆是否正在通电 */
static uint32_t push_off_tick[N_PUSH] = {0};   /* 该断电的时刻（10ms 节拍） */

/* 红外延时触发：红外上升沿先登记，延时到点后由 fire_poll 推继电器 */
static uint8_t  fire_pending[N_PUSH]   = {0};   /* 1 = 推杆将要延时触发 */
static uint32_t fire_at_tick[N_PUSH]   = {0};   /* 该触发推杆的时刻（10ms 节拍） */

/* 卡料检测：推杆动作后 500ms 检查红外是否仍被挡 */
static uint8_t  jam_check_pending[N_PUSH] = {0};   /* 1=等待检测卡料 */
static uint32_t jam_check_tick[N_PUSH]    = {0};   /* 该检查的时刻（10ms 节拍） */

/* 蜂鸣器报警状态机 */
static uint8_t  buzzer_beeps_left  = 0;    /* 剩余响铃次数 */
static uint8_t  buzzer_on          = 0;    /* 1=蜂鸣器正在响，0=静音 */
static uint8_t  buzzer_phase_ticks = 0;    /* 防止蜂鸣器连续鸣叫 当前相位剩余 10ms 数 */

/* 10ms 节拍的 millis 基准 */
static uint32_t last_tick_ms = 0;

/* ---------- MQTT 上云状态 ---------- */
#if MQTT_ENABLE
#include <WiFi.h>
#include <PubSubClient.h>//MQTT协议头文件
static WiFiClient   mqtt_wifi_client;// 向系统申请一块内存，按照 WiFiClient 这个类的规则，创建一个名叫 mqtt_wifi_client 的网络连接对象
static PubSubClient mqtt_client(mqtt_wifi_client);//带参实例化
static uint32_t     mqtt_seq      = 0;   /* 消息序号，App 端可判断乱序/丢包 */
static uint32_t     mqtt_last_retry = 0; /* 单位ms断线重试节流 （防止频繁重连卡死cpu）*/

/* 连接 WiFi + MQTT（失败不影响本地分拣，只重试不阻塞主循环） */
static void mqtt_ensure_connected(void)
{
    static uint32_t wifi_retry = 0;//重试
    

    if (WiFi.status() != WL_CONNECTED)//WL  Wifi Library
    {
        /* 只有“没这个热点”或“密码错”才重开；WL_IDLE_STATUS（正在连）绝不碰 */
        if ((WiFi.status() == WL_NO_SSID_AVAIL || WiFi.status() == WL_CONNECT_FAILED)
            && millis() - wifi_retry >= 30000)
        {
            wifi_retry = millis();//重试时间
            WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
            Serial.printf("[WiFi] retry, status=%d\n", (int)WiFi.status());
        }
        return;//退出等待下次连接
    }
    if (!mqtt_client.connected())
    {
        if (millis() - mqtt_last_retry >= 5000)
        {
            mqtt_last_retry = millis();
            mqtt_client.connect(MQTT_CLIENT_ID, MQTT_USER, MQTT_PASS);
            if (mqtt_client.connected())
                Serial.println("[MQTT] connected");
        }
        return;
    }
    mqtt_client.loop();//MQTT 向中转发送心跳包 协议级别的小包
}

static const char *defect_name(uint8_t dt)
{
    switch (dt)
    {
        case DT_OK:      return "OK";
        default:         return "NG";// DT_OTHER 走这
    }
}

/* 检测结果上云：{"seq":12,"label":"M8_f","ok":"OK","defect":"OK","mm":"12.94"} */
static void mqtt_publish_result(const char *label, uint8_t ok, uint8_t dt)
{
    if (!mqtt_client.connected()) return;//检查mqtt连接
    char payload[128];//待发送字符数组地址
    snprintf(payload,
             sizeof(payload),
             "{\"seq\":%u,\"label\":\"%s\",\"ok\":\"%s\",\"defect\":\"%s\",\"mm\":\"%s\"}",
             (unsigned)(++mqtt_seq),
              label,
             ok ? "OK" : "NG",
             defect_name(dt), 
             parsed_mm)
             ;//目标地址，目标大小，格式模板，（前三个是固定的参宿含义，后面根据第三个格式模版定义的%决定后面的参数个数）后面的对应填模板中的%
    mqtt_client.publish(MQTT_TOPIC_RESULT, payload);//发布到中转站
}

/* 卡料报警上云：{"seq":13,"event":"JAM"} JAM卡料，ESTOP*/
static void mqtt_publish_alarm(const char *event)//同样是检测联网，定义数组，规范填入数据，发布
{
    if (!mqtt_client.connected()) return;
    char payload[64];
    snprintf(payload, sizeof(payload),
             "{\"seq\":%u,\"event\":\"%s\"}",
             (unsigned)(++mqtt_seq),
            event
            );
    mqtt_client.publish(MQTT_TOPIC_ALARM, payload);//字符串首地址，传递的数组地址
}
#endif


/* ===========================================================================
   第三部分：推杆
   =========================================================================== */

static void relay_write(uint8_t pin, uint8_t on)//on=1 闭合继电器
{
    uint8_t level = on ? (RELAY_ACTIVE_LOW ? 0 : 1)
                       : (RELAY_ACTIVE_LOW ? 1 : 0);// 真：假
    digitalWrite(pin, level);
}

static void all_push_off(void)  //推杆复位
{
    uint8_t i;
    for (i = 0; i < N_PUSH; i++) relay_write(PUSH_PIN[i], 0);
}

static void push_fire_async(uint8_t idx)    //非阻塞式激发电磁铁
{
    if (idx >= N_PUSH) return;//看看推杆号是否合法（大于总推杆号肯定不合法）
    Serial.printf("[PUSH] fire idx=%d\n", idx);   // 临时调试：推杆逻辑是否触发
    relay_write(PUSH_PIN[idx], 1);
    push_active[idx]   = 1;//及时对继电器开启状态进行记录
    push_off_tick[idx] = tick_10ms_count + PULSE_MS / 10;//计算继电器关闭时间

    /* 安排卡料检测：PULSE_MS 通电 + 200ms 回缩  后 */
    jam_check_pending[idx] = 1;//置一说明有待检查的任务，到时间了就去检查后置零（防止频繁检查）
    jam_check_tick[idx]    = tick_10ms_count + (PULSE_MS + 200) / 10;
}

static void push_poll(void)
{
    uint8_t i;
    for (i = 0; i < N_PUSH; i++)
    {
        if (push_active[i] && (int32_t)(tick_10ms_count - push_off_tick[i]) >= 0)
        {
            relay_write(PUSH_PIN[i], 0);//到时间关闭继电器
            push_active[i] = 0;//及时对继电器状态进行记录
        }
    }
}

/* 延时触发 轮询 ：红外物理电平下降沿登记后，延时到点才真正推继电器 */
static void fire_poll(void)
{
    uint8_t i;
    for (i = 0; i < N_PUSH; i++)
    {
        if (fire_pending[i] && (int32_t)(tick_10ms_count - fire_at_tick[i]) >= 0)
        {
            fire_pending[i] = 0;//推杆已触发
            push_fire_async(i);//触发推杆
        }
    }
}

/* 触发卡料报警：响 3 声，每声 100ms，间隔 100ms，不阻塞 */
static void buzzer_alarm(const char* event)
{
    if (buzzer_on || buzzer_phase_ticks > 0) return;  /* 已在响或者距离上次响的时间太近，不重复触发 */

    buzzer_beeps_left  = 3;//leave剩余次数
    buzzer_on          = 1;// 开启状态
    buzzer_phase_ticks = 10;   /* 第一声响 100ms */
    digitalWrite(BUZZER_PIN, 1);//这个10ms里先写下开启

    #if MQTT_ENABLE
        mqtt_publish_alarm(event);      /* 紧急停机报警同步上云，远程可见 */
    #endif
}
#if SELF_TEST   //自检测试模式
    static void push_fire_block(uint8_t idx)//推杆触发 阻塞式
    {
        if (idx >= N_PUSH) return;

        relay_write(PUSH_PIN[idx], 1);
        delay(PULSE_MS);
        relay_write(PUSH_PIN[idx], 0);
    }

    static void self_test(void)//初始化中使用
    {
        uint8_t i;
        for (i = 0; i < N_PUSH; i++)
        {
            push_fire_block(i);
            delay(700);
        }
        digitalWrite(BUZZER_PIN, 1);
        delay(200);
        digitalWrite(BUZZER_PIN, 0);
    }
#endif


/* ===========================================================================
   传送带驱动板串口指令（CONV_TX=GPIO8, 115200, 8N1, 16进制, 无校验）
   =========================================================================== */
static const uint8_t CMD_FWD[3][8] = {
    {0xFF,0xFF,0x01,0x04,0x03,0x3F,0x00,0xB8},
    {0xFF,0xFF,0x01,0x04,0x03,0x40,0x01,0xB6},
    {0xFF,0xFF,0x01,0x04,0x03,0x41,0x64,0x52},
};
static const uint8_t CMD_REV[3][8] = {
    {0xFF,0xFF,0x01,0x04,0x03,0x3F,0x00,0xB8},
    {0xFF,0xFF,0x01,0x04,0x03,0x40,0x02,0xB5},
    {0xFF,0xFF,0x01,0x04,0x03,0x41,0x64,0x52},
};
static const uint8_t CMD_STOP[8] = {0xFF,0xFF,0x01,0x04,0x03,0x41,0x00,0xB6};

#define CONV_GAP_MS  50    /* 前进/后退三条指令之间的间隔(ms) */

static void conv_send(const uint8_t *d, uint8_t n) { Serial1.write(d, n);/*从 d 指向的内存地址开始，一口气连续发送 n 个字节”。*/ }


/* ===========================================================================
   第四部分：10ms 节拍 心跳灯翻转——串口接收指示灯——红外1,2,压电1,2,3,按键3个消抖，串口0打印状态，蜂鸣器状态机切换
   =========================================================================== */

static void tick_10ms(void)
{
    uint8_t i;   
    tick_10ms_count++;

    /* 心跳灯：固定 500ms 翻转一次，不受串口影响 */
    if (++heartbeat_count >= 50)
    {
        heartbeat_count = 0;//心跳灯计时器清零
        digitalWrite(LED_PIN, !digitalRead(LED_PIN));//反转
    }

    /* 串口收指示灯：倒计时到 0 就熄灭 */
    if (rx_led_countdown > 0)
    {
        rx_led_countdown--;
        if (rx_led_countdown == 0)
            digitalWrite(RX_IND_PIN, 1);
    }


    /* 红外1 消抖：挡光读低，连续 3 次（30ms）确认 */
    if (digitalRead(IR1_PIN) == 0)
    {
        ir1_filter++;
        if (ir1_filter >= 3) { ir1_filter = 3; ir1_stable = 1; }
    }
    else
    {
        if (ir1_filter > 0) ir1_filter--;
        if (ir1_filter == 0) ir1_stable = 0;
    }

    /* 红外2 消抖 */
    if (digitalRead(IR2_PIN) == 0)//低电平遮挡了
    {
        ir2_filter++;
        if (ir2_filter >= 3) { ir2_filter = 3; ir2_stable = 1; }
    }
    else
    {
        if (ir2_filter > 0) ir2_filter--;
        if (ir2_filter == 0) ir2_stable = 0;
    }

    /* 三路压电消抖：高电平有效，连续 3 次（30ms）确认触发 */
    for (uint8_t pi = 0; pi < N_PZ; pi++)
    {
        if (digitalRead(PZ_PIN[pi]) == HIGH)
        {
            if (++pz_filter[pi] >= 3) { pz_filter[pi] = 3; pz_stable[pi] = 1; }//前置自增
        }
        else
        {
            if (pz_filter[pi] > 0) pz_filter[pi]--;
            if (pz_filter[pi] == 0) pz_stable[pi] = 0;
        }
    }

    // 调试：三路原始电平任一变化就打印
    #if PZ_IR_debug
    {//大括号防止bdg 变量作用域 出这个区域
        static uint8_t dbg[3] = {9,9,9};
        for (uint8_t pi = 0; pi < N_PZ; pi++) {
            uint8_t r = digitalRead(PZ_PIN[pi]);
            if (r != dbg[pi]) {
                dbg[pi] = r;
                Serial.printf("[BOX%d] raw=%d\n", pi+1, r);
            }
        }
    }
    
    // 临时调试：红外1 状态变化时打印
    static uint8_t ir1_last_dbg = 0;
    if (ir1_stable != ir1_last_dbg) {
        ir1_last_dbg = ir1_stable;
        Serial.printf("[IR1] stable = %d\n", ir1_stable);
    }

    // 临时调试：红外2 状态变化时打印
    static uint8_t ir2_last_dbg = 0;
    if (ir2_stable != ir2_last_dbg) {
        ir2_last_dbg = ir2_stable;
        Serial.printf("[IR2] stable = %d\n", ir2_stable);
    }
    #endif

    /* ===== 传送带按钮消抖：内部上拉，按下读低，连续3次(30ms)确认 ===== */
    /* 调试：三个脚电平任一变化就打印，先确认按钮有没有被读到 */
    {
        static uint8_t s_stop=99, s_fwd=99, s_rev=99;//state
        uint8_t r_stop = digitalRead(KEY_STOP_PIN);//read
        uint8_t r_fwd  = digitalRead(KEY_FWD_PIN);
        uint8_t r_rev  = digitalRead(KEY_REV_PIN);
        if (r_stop!=s_stop || r_fwd!=s_fwd || r_rev!=s_rev) {
            s_stop=r_stop; s_fwd=r_fwd; s_rev=r_rev;
            Serial.printf("[KEY] stop=%d fwd=%d rev=%d\n", r_stop, r_fwd, r_rev);
            Serial.println();
        }
    }
    if (digitalRead(KEY_STOP_PIN) == 0) { if(++key_stop_filter>=3){key_stop_filter=3; key_stop_stable=1;} }
    else { if(key_stop_filter>0) key_stop_filter--; if(key_stop_filter==0) key_stop_stable=0; }
    if (digitalRead(KEY_FWD_PIN) == 0)   { if(++key_fwd_filter>=3)  {key_fwd_filter=3;   key_fwd_stable=1;} }
    else { if(key_fwd_filter>0) key_fwd_filter--; if(key_fwd_filter==0) key_fwd_stable=0; }
    if (digitalRead(KEY_REV_PIN) == 0)   { if(++key_rev_filter>=3)  {key_rev_filter=3;   key_rev_stable=1;} }
    else { if(key_rev_filter>0) key_rev_filter--; if(key_rev_filter==0) key_rev_stable=0; }

    /* 按是否按下标志综合两次判断  触发对应串口指令 */
    if (key_fwd_stable==1 && key_fwd_last==0) {
        conv_send(CMD_FWD[0],8); delay(CONV_GAP_MS);
        conv_send(CMD_FWD[1],8); delay(CONV_GAP_MS);
        conv_send(CMD_FWD[2],8);//内部是串口1,Serial1.write以十六进制发送
        Serial.println("[CONV] FWD");//发给电脑（串口0），print以文本数据发送
    }
    if (key_rev_stable==1 && key_rev_last==0) {
        conv_send(CMD_REV[0],8); delay(CONV_GAP_MS);
        conv_send(CMD_REV[1],8); delay(CONV_GAP_MS);
        conv_send(CMD_REV[2],8);
        Serial.println("[CONV] REV");
    }
    if (key_stop_stable==1 && key_stop_last==0) {
        conv_send(CMD_STOP,8);
        Serial.println("[CONV] STOP");
        buzzer_alarm("ESTOP");   /* 急停本地蜂鸣报警并上传到云端 */
    }
    key_stop_last=key_stop_stable; key_fwd_last=key_fwd_stable; key_rev_last=key_rev_stable;
    //及时更新按键状态

        /* ===== 卡料检测：推杆动作后 500ms 查红外 ===== */
    for (i = 0; i < N_PUSH; i++)
    {
        if (jam_check_pending[i] &&
            (int32_t)(tick_10ms_count - jam_check_tick[i]) >= 0)//如果需要检查卡料并且也到时间的话
        {
            jam_check_pending[i] = 0;

            /* 推杆1 看红外1，推杆2 看红外2 */
            uint8_t ir_state = (i == 0) ? ir1_stable : ir2_stable;

            if (ir_state == 1)   /* 仍挡光 = 卡料 */
            {
                buzzer_alarm("JAM");/*卡料时间报警*/
            }
        }
    }

    /* ===== 蜂鸣器报警状态机 ===== */
    if (buzzer_phase_ticks > 0)//计时没到0
    {
        buzzer_phase_ticks--;
    }
    else if (buzzer_on)//到时间了而且蜂鸣器正在响
    {
        /* 响的相位结束 → 进静音 */
        digitalWrite(BUZZER_PIN, 0);
        buzzer_on          = 0;
        buzzer_phase_ticks = 10;   /* 静音 100ms */
    }
    else if (buzzer_beeps_left > 0)//到时间了且没响，而且还需要响，
    {
        /* 静音结束 → 还有剩余次数就再响 */
        buzzer_beeps_left--;//响完了一次
        if (buzzer_beeps_left > 0)
        {
            digitalWrite(BUZZER_PIN, 1);
            buzzer_on          = 1;
            buzzer_phase_ticks = 10;
        }
        /* 否则全部结束，buzzer_beeps_left = 0，自然停止 */
    }
}



/* ===========================================================================
   第五部分：协议解析
   =========================================================================== */
//  #M8_f,OK,12.94
static uint8_t parse_line(char *s)
{
    char   *p = s;
    uint8_t ok = 0;

    if (*p != '#') return 0;//#开头
    p++;

    /* 读取标签段：#后面到第一个逗号之前 */
    {
        char *lbl = parsed_label;
        size_t i = 0;
        while (*p != ',' && *p != '\0' && *p != '\r' && i < sizeof(parsed_label) - 1)
        {
            lbl[i++] = *p++;
        }//第一个规格全存进去   1
        lbl[i] = '\0';
        if (*p != ',') return 0;// 循环是因为遇到了 ',' 停下的吗？不是的话格式错了
        p++;//跳过逗号
    }

    if      (p[0] == 'O' && p[1] == 'K') { ok = 1; p += 2; }
    else if (p[0] == 'N' && p[1] == 'G') { ok = 0; p += 2; }
    else return 0;//第二段格式错误

    if (*p != ',') return 0;
    p++;

    /* mm段 */
    {
        const char *mm_start = p;
        while (*p!=',' &&*p != '\0' && *p != '\r' && *p != '\n') p++;
        size_t mm_len = (size_t)(p - mm_start);
        if (mm_len >= sizeof(parsed_mm)) mm_len = sizeof(parsed_mm) - 1;//长度太长截断
        memcpy(parsed_mm, mm_start, mm_len);
        parsed_mm[mm_len] = '\0';
    }
    
    parsed_ok     = ok;//2 存储质量的信息
    parsed_defect = ok ? DT_OK : DT_OTHER;//3 具体缺陷类型
    return 1;
}


/* ===========================================================================
   第六部分：路由
   =========================================================================== */

/* 返回要推的推杆编号（0=推杆1；1=推杆2）；-1=不推
   路由规则：
     推杆1：M8_f, M8_f_x, M8_m, M8_m_x, P_R, P_R_x
     推杆2：M10_f, M10_f_x, M10_m, M10_m_x, P_B, P_B_x
     不推：P_Y, P_Y_x
*/
static int8_t route(const char *label, uint8_t ok, uint8_t dt)
{
    if(Pick_Size){
        (void)ok;
        (void)dt;
        
        /* 推杆1：M8系列 + 红瓶盖 */
        if (strncmp(label, "M8_f", 4) == 0)  return 0;
        if (strncmp(label, "M8_m", 4) == 0)  return 0;
        if (strncmp(label, "P_R", 3) == 0)   return 0;

        /* 推杆2：M10系列 + 蓝瓶盖 */
        if (strncmp(label, "M10_f", 5) == 0) return 1;
        if (strncmp(label, "M10_m", 5) == 0) return 1;
        if (strncmp(label, "P_B", 3) == 0)   return 1;

        /* 黄瓶盖不推 */
        return -1;
    }
    else{
        (void)label;
        
        /*推杆1: 残次品*/
        if (!ok)
        {
            return 0;
        }
        /*推杆2: 优良品*/
        else
        {
            return 1;
        }
    }
    
}


/* ===========================================================================
   第七部分：结果队列（存取 取有效值）
   =========================================================================== */

static void vq_push(VQueue *v, const char *label, uint8_t ok, uint8_t dtype)
{
    uint8_t next = (uint8_t)((v->head + 1) % VQ_SIZE);//算下一个位置
    if (next == v->tail)//说明满了
    {
        v->tail = (uint8_t)((v->tail + 1) % VQ_SIZE);   /* 满了踢最老，腾地方 */
    }
    strncpy(v->q[v->head].label, label, sizeof(v->q[v->head].label) - 1);//字符串前几个复制
    v->q[v->head].label[sizeof(v->q[v->head].label) - 1] = '\0';//尾部放字符串结束符
    v->q[v->head].ok    = ok;
    v->q[v->head].dtype = dtype;//缺陷类型
    v->q[v->head].tick  = tick_10ms_count;
    v->head = next;//（队列）头存尾取
}//队列存数据

static uint8_t vq_pop(VQueue *v, Verdict *out)
{
    if (v->tail == v->head) return 0;//空的退出
    *out = v->q[v->tail];//取出尾指针的数据
    v->tail = (uint8_t)((v->tail + 1) % VQ_SIZE);//尾指针++
    return 1;
}//队列取数据

static uint8_t vq_empty(VQueue *v)//判空函数，如果头尾指针相等
{
    return (v->tail == v->head);
}

/* 从队列里取一颗没过期的。取到返回 1，否则返回 0 */
static uint8_t vq_pop_valid(VQueue *v, Verdict *out)
{
    Verdict tmp;
    while (vq_pop(v, &tmp))//没取到有效值就一直取
    {
        if ((uint32_t)(tick_10ms_count - tmp.tick) <= VERDICT_TIMEOUT_MS / 10)//取一个没有超时的结果
        {
            *out = tmp;
            return 1;
        }
    }
    return 0;
}


/* ===========================================================================
   第八部分：串口收字节（Serial = UART0 收 Python + 打日志，都走 COM22）
   =========================================================================== */

static void uart_poll(void)
{
    while (Serial.available())//看到返回还没取出的字节数 如果没看见串口缓存数据返回0,
    {
        char c = (char)Serial.read();//FIFO读出一个字节（缓存器少一个字节）

        if (c == '\n')//是换行，要结尾了吗
        {
            if (rx_length > 0)
            {
                rx_buffer[rx_length] = '\0';//字符串封口
                memcpy((void *)received_line, rx_buffer, (size_t)rx_length + 1);// 复制 长度再加上\0
                line_ready = 1;//收到一行数据后修改标志位

                digitalWrite(RX_IND_PIN, 0);  // 低电平点亮接收指示LED
                rx_led_countdown = RX_LED_TICKS;

                #if Serial_Rx_Test
                Serial.printf("[RX] %s\n", rx_buffer);  // 收到一行打印一次
                #endif

                rx_length = 0;
            }
        }
        else if (c != '\r')//不是换行也不是 回车  
        {
            if (rx_length < LINE_BUF - 1) rx_buffer[rx_length++] = c;//如果接收区长度小于缓冲区，则存入接收区
            else rx_length = 0;                                      //如果接收区长度大于缓冲区，则清空接收区
        }
    }
}


/* ===========================================================================
   第九部分：初始化 + 主循环
   =========================================================================== */

static void Board_Init(void)
{
    uint8_t i;

    pinMode(IR1_PIN, INPUT_PULLUP);
    pinMode(IR2_PIN, INPUT_PULLUP);
    for (uint8_t pi = 0; pi < N_PZ; pi++) pinMode(PZ_PIN[pi], INPUT_PULLDOWN);  /* 高有效，未接的脚下拉到地防浮空误触发 */
    pinMode(KEY_STOP_PIN, INPUT_PULLUP);
    pinMode(KEY_FWD_PIN, INPUT_PULLUP);
    pinMode(KEY_REV_PIN, INPUT_PULLUP);

    pinMode(LED_PIN, OUTPUT);
    pinMode(RX_IND_PIN, OUTPUT);
    pinMode(BUZZER_PIN, OUTPUT);
    for (i = 0; i < N_PUSH; i++) pinMode(PUSH_PIN[i], OUTPUT);

    all_push_off();
    digitalWrite(LED_PIN, 1);
    digitalWrite(RX_IND_PIN, 1);
    digitalWrite(BUZZER_PIN, 0);

    Serial.begin(115200);//UART0 → CH340K → COM22，日志和 Python 协议共用这一个口
    Serial.setDebugOutput(true); // 让底层库的报错也走串口0
    #if ARDUINO_USB_CDC_ON_BOOT
    Serial.setTxTimeoutMs(0);/* 发送缓冲满时立刻放弃，永不等待主循环 */
    #endif
    Serial1.begin(115200, SERIAL_8N1, -1, CONV_TX_PIN);  /*波特率、数据格式(8数据位，无校验，1停止位)、RX引脚、TX引脚 传送带驱动板，只发不收 */
}

void setup()
{
    Board_Init();

    delay(500);
    Serial.println();
    Serial.println("===== 灵眼智选 ESP32-S3 启动 =====");
    Serial.printf("Chip   : %s  rev %d\n", ESP.getChipModel(), ESP.getChipRevision());//格式化输出芯片型号和版本
    Serial.println();
    Serial.printf("CPU    : %d MHz\n", ESP.getCpuFreqMHz());
    Serial.println();
    Serial.printf("Flash  : %u bytes\n", ESP.getFlashChipSize());
    Serial.println();
    Serial.printf("PSRAM  : %u bytes\n", ESP.getPsramSize());
    Serial.println();
    Serial.printf("FreeRAM: %u bytes\n", ESP.getFreeHeap());
    Serial.println();
    Serial.println("=================================");

#if MQTT_ENABLE
    /* 连接 WiFi（不阻塞主流程：连不上自动重试，本地分拣照常跑） */
    WiFi.mode(WIFI_STA);//station站点
    WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
    WiFi.setAutoReconnect(true);
    Serial.printf("[WiFi] connecting to %s ...\n", WIFI_SSID);
    mqtt_client.setServer(MQTT_HOST, MQTT_PORT);//这是服务者（邮局的人）
#endif

#if SELF_TEST
    self_test();
#endif

    last_tick_ms = millis();//正式开始10ms节拍计时
}

void loop()
{
    /* ---------- 0) 10ms 节拍 ---------- */
    {
        uint32_t now = millis();
        if (now - last_tick_ms >= 10)
        {
            last_tick_ms = now;
            tick_10ms();
        }
    }

    #if MQTT_ENABLE
        /* ---------- 0.2) WiFi/MQTT 保持连接（断线自动重连，不影响分拣） ---------- */
        mqtt_ensure_connected();//没网联网，MQTT断开就重连（连上打印成功），如果都连接着给MQTT中转站发心跳，防止被中转站踢下去
    #endif

    /* ---------- 0.5) 串口收字节 ---------- */
    uart_poll();//查看是否收到数据并进行解析，存到received_line

    /* ---------- 1) 收到一行 → 按 route 分到对应推杆队列 ---------- */
    if (line_ready)
    {
        char buf[LINE_BUF];

        memcpy(buf, (void *)received_line, sizeof(buf));//对齐拷贝，安全高效
        line_ready = 0;

        if (parse_line(buf))//解析这一行，看是否是符合协议
        {
            int8_t idx = route(parsed_label, parsed_ok, parsed_defect);//根据标签返回要推的路的编号
            if (idx >= 0)
                vq_push(&verdict_queues[idx], parsed_label, parsed_ok, parsed_defect);//将结果放到检测结果队列里

            #if MQTT_ENABLE
                /* 检测结果实时上云，手机/网页远程查看 */
                mqtt_publish_result(parsed_label, parsed_ok, parsed_defect);
            #endif
        }
    }

    /* ---------- 2) 该松的推杆松掉 ---------- */
    push_poll();

    /* ---------- 2.1) 延时到点的推杆触发 ---------- */
    fire_poll();//先松开再触发，防止状态干扰

    /* ---------- 2.2) MQTT心跳：每2秒发一次设备状态 ---------- */
    {
        static unsigned long last_hb = 0;
        if (millis() - last_hb > 2000) {
            last_hb = millis();
            #if MQTT_ENABLE
                        if (mqtt_client.connected()) {
                            char hb[192];
                            snprintf(hb,sizeof(hb),
                                "{\"ir1\":%d,\"ir2\":%d,\"push\":%d,\"box1\":%u,\"box2\":%u,\"box3\":%u,\"ip\":\"%s\"}",
                                ir1_stable,
                                ir2_stable,
                                (push_active[0] || push_active[1]) ? 1 : 0,
                                (unsigned)pz_count[0], 
                                (unsigned)pz_count[1],
                                (unsigned)pz_count[2],
                                WiFi.localIP().toString().c_str());//先看ip，再转成字符串，再转成C语言兼容的字符串
                            mqtt_client.publish(MQTT_TOPIC_STATUS, hb);//MQTT心跳发布，主题，发送内容（设备状态）
                        }
            #endif
        }
    }

    /* ---------- 3) 红外1 上升沿 → 处理队列0 → 推杆1 ---------- */
    {
        uint8_t ir_now  = ir1_stable;
        uint8_t ir_edge = (ir_now && !ir1_last);//判断上升沿
        ir1_last = ir_now;//及时更新状态

        if (ir_edge && !vq_empty(&verdict_queues[0]))//上升沿而且检测结果里有内容
        {
            Verdict v;
            if (vq_pop_valid(&verdict_queues[0], &v))//从队列里取出一个放到V里
            {
                /* 延时 IR_FIRE_DELAY_MS 再推：先登记，到点由 fire_poll 触发 */
                fire_pending[0] = 1;
                fire_at_tick[0] = tick_10ms_count + IR_FIRE_DELAY_MS / 10;
            }
        }
    }

    /* ---------- 4) 红外2 上升沿 → 处理队列1 → 推杆2 ---------- */
    {
        uint8_t ir_now  = ir2_stable;
        uint8_t ir_edge = (ir_now && !ir2_last);
        ir2_last = ir_now;

        if (ir_edge && !vq_empty(&verdict_queues[1]))
        {
            Verdict v;
            if (vq_pop_valid(&verdict_queues[1], &v))
            {
                /* 延时 IR_FIRE_DELAY_MS 再推：先登记，到点由 fire_poll 触发 */
                fire_pending[1] = 1;
                fire_at_tick[1] = tick_10ms_count + IR_FIRE_DELAY_MS / 10;
            }
        }
    }

    /* ---------- 5) 三路压电上升沿 → 落料计数（高有效，冷却去重） ---------- */
    for (uint8_t pi = 0; pi < N_PZ; pi++)
    {
        uint8_t pz_now  = pz_stable[pi];
        uint8_t pz_edge = (pz_now && !pz_last[pi]);// 当前是1，且上一次是0，这就是上升沿
        pz_last[pi] = pz_now;//仍然是要及时对压电传感器状态进行更新

        if (pz_edge &&
            (int32_t)(tick_10ms_count - pz_last_tick[pi]) >= (int32_t)(PZ_COOLDOWN_MS / 10))//无符号数溢出安全的“冷却时间”判定
        {
            pz_last_tick[pi] = tick_10ms_count;
            pz_count[pi]++;         //落料计数+1
            Serial.printf("[BOX%d] 落料计数 = %u\n", pi+1, (unsigned)pz_count[pi]); //打印日志  这个是经过消抖和冷却去重后的数
        }
    }
}