# -*- coding: utf-8 -*-
# 文档字符串 
""" 
灵眼智选 · eyes_1_V2.py  ——  YOLO 目标检测版视觉识别
===============================================================================
和 eyes_1_v1.py 的区别：
  · 不再手写二值化/轮廓拟合/对边距，改用训练好的 YOLO 模型直接识别
  · 输出协议帧完全一样：#M8,OK,OK,12.94
  · ESP32 主程序、继电器、红外、MQTT 全部不用动

需要准备：
  1. 训练好的模型文件 best.pt（YOLOv8nano 即可），放到本脚本同目录
  2. 装依赖：  D:\\Python\\python.exe -m pip install ultralytics
  3. 按你训练时的类别名，改下面 LABEL_MAP 这张表

用法：
  python eyes_1_V2.py                      # 摄像头实时跑
  python eyes_1_V2.py --model best.pt      # 指定模型路径
  python eyes_1_V2.py --no-serial          # 只看不发串口
  python eyes_1_V2.py --image test.jpg     # 单张图测试
"""

import argparse #读取命令行参数
import os       #操作系统文件等
import time     #时间库

import cv2      #OpenCV图像处理库(读取图片，摄像头取流)
import numpy as np  #数学库(矩阵运算)

# pyserial 没装也能跑（只是发不出去）
try:
    import serial
    import serial.tools.list_ports
except ImportError:
    serial = None

# ultralytics 是 YOLO 的推理库，没装会给提示
try:
    from ultralytics import YOLO
except ImportError:
    YOLO = None

# ===========================================================================
# 配置区
# ===========================================================================

# 脚本所在目录的绝对路径：双击运行或从别的目录启动，都能找到 best.pt / calibration.txt
_HERE = os.path.dirname(os.path.abspath(__file__))

# 模型文件：训练完从 runs/detect/train/weights/best.pt 拷过来
MODEL_PATH = os.path.join(_HERE, "best.pt")

# 置信度阈值：低于这个分数的检测结果扔掉
# 0.10 是故意压低的：YOLOv8n + 256 输入分数普遍不高，抬阈值会频繁漏检；
# 误检留给后面的多帧投票压掉，比在这一步漏掉强
CONF_THRESHOLD = 0.10

# mm/像素：对边距像素 × K = 实际毫米
# 按 T 键现场标定，会自动存到 calibration.txt，下次启动自动读
K_FILE = os.path.join(_HERE, "calibration.txt")
K_FACTOR = 0.145   # 默认值，标定后自动覆盖



# 开机读上次标定的 K；文件没有/内容坏了就保持默认，不让程序起不来
def load_k():
    global K_FACTOR  #模块级的K_FACTOR（K因子）,没有的话下面的赋值只改局部，外面不变
    if os.path.exists(K_FILE):
        try:
            with open(K_FILE, "r") as f:  #以只读方式打开文件。with 是“用完自动关闭文件”，不用手写f.close，并且中间出错了也会自动关
                K_FACTOR = float(f.read().strip()) #.read()读取文件内容，.strip()去除空白字符，float(...)转换为浮点数
                print("[标定] 读取 K=%.4f" % K_FACTOR)
        except Exception:
            pass

# 标定结果立即落盘，下次启动直接生效
def save_k(k):
    with open(K_FILE, "w") as f:
        f.write(str(k))
    print("[标定] 已保存 K=%.4f" % k)

# 模块一加载就执行，保证后面任何地方用 K_FACTOR 都是标定后的值
load_k()

# ---- 串口（发给 ESP32）----
# COM22 = 板载 CH340K → ESP32 的 UART0，日志和协议都走这一个口
SERIAL_PORT = "COM22"      # 固定串口号，没连上就退出
SERIAL_BAUD = 115200

# ---- 传送带区域线（占画面宽度比例）----
# 右边的线是"开始"：螺母从右往左跨过它开始收集
# 左边的线是"结束"：螺母跨过它就投票发串口
START_LINE_X = 0.85   # 右边 85% 处
END_LINE_X   = 0.15   # 左边 15% 处

# 摄像头编号：优先 1 号（USB 相机），笔记本内置的 0 号常被别的程序占着
CAM_CANDIDATES = [1, 0, 2, 3]
FRAME_W, FRAME_H = 1280, 720    #元组解包


# ===========================================================================
# 串口工具
# ===========================================================================
# 自动找口：跳过蓝牙虚拟串口（BTHENUM 会凭空多出 COM7/COM8），
# 优先描述里带 usb/ch340/cp210/ftdi 的真串口芯片，找不到再退回其它口
def pick_serial_port(explicit=None):    # explicit=None是设置默认值，到时候传不传参数都行，明确制定的
    if serial is None:  #这说明pyserial没装，无法导入
        return None
    if explicit:
        return explicit
    usb_like, others = [], []       #两个列表，分成像usb的和其他
    for p in serial.tools.list_ports.comports():    #遍历系统里所有串口设备，每个设备叫 p。comports() 是 pyserial 提供的方法，返回当前所有 COM 口。
        desc = (p.description or "").lower()    #取设备描述文字p.description or ""：描述可能是 None，None or "" 得到 ""，避免后面出错。并且转小写
        hwid = (p.hwid or "").upper()   #硬件id转大写
        # 蓝牙串口必须排掉：它不是板子，打开只会超时
        if hwid.startswith("BTHENUM") or "bluetooth" in desc or "蓝牙" in desc: #设备描述 以 BTHENUM开头（蓝牙枚举)或者中英文蓝牙
            continue    #跳过
        if any(k in desc for k in ("usb", "ch340", "cp210", "ftdi", "stlink")): #符合特征关键词的划分到usb数组
            usb_like.append(p.device)   #把当前这个 USB 串口的名字（COM22），加进 usb_like 列表
        else:
            others.append(p.device)
    return usb_like[0] if usb_like else (others[0] if others else None) #usb_like虽然是数组但是python里会自动判断是否为空，python任何东西都能判断真假


# timeout=0 → 读不阻塞，没数据立刻返回，主循环不会被串口拖住；
# write_timeout=0.1 → ESP32 端缓冲满时最多等 0.1 秒，避免 ser.write() 把整个视觉程序卡死
def open_serial(port=None, baud=SERIAL_BAUD, quiet=False):
    if serial is None:
        print("[串口] 没装 pyserial。装法: D:\\Python\\python.exe -m pip install pyserial")
        return None
    name = port or SERIAL_PORT or pick_serial_port()  # 优先级：--port （命令行传得）> 代码里的 COM22 > 自动找（上面找的）or来分开，前面的优先级大
    try:
        ser = serial.Serial(name, baud, timeout=0, write_timeout=0.1)  # 独占打开，监视器占着这个口就会失败 timeout=0不等，timeout=None永远等，1是一秒
        # CH340K 刚打开要几百毫秒稳定，等一下再发第一帧不容易丢
        time.sleep(0.2) #打开串口等200毫秒稳定了再发
        print("[串口] 已打开 %s @ %d" % (name, baud))
        return ser  #串口对象
    except Exception as e:
        print("=" * 60)
        print("[串口] 打开 %s 失败：%s" % (name, e))
        print("请检查：")
        print("  1. ESP32 是否插好（当前串口号:%s）" % name)
        print("  2. 是否被串口监视器/其他程序占用")
        print("  3. 在设备管理器里确认串口号，改代码顶部 SERIAL_PORT")
        print("=" * 60)
        return None


# 把 ESP32 回传的日志读掉丢弃。Python 只写不读时，Windows 串口驱动的 4KB 接收缓冲会堆满 →
# CH340 不再从 ESP32 收数据 → ESP32 的 printf 阻塞 → loop 停转 → 按键、急停全都没反应
def drain_serial(ser):
    """把 ESP32 从 COM22 回传的日志读掉并丢弃，防止驱动接收缓冲堆满。"""
    if ser is None:
        return 0
    try:
        n = ser.in_waiting  # 缓冲里当前积了多少字节
        if n:
            ser.read(n)
            return n
    except Exception:
        pass
    return 0


# 协议帧：#类别,OK/NG,对边距两位小数，行尾 \n；ESP32 那边 uart_poll 按行解析
def format_frame(label, ok, af_mm):
    """拼协议帧：#M8_f,OK,13.50"""
    return "#%s,%s,%.2f" % (label, "OK" if ok else "NG", af_mm)  #真值 → 条件 → 假值。


# ===========================================================================
# 在 YOLO 框内二值化量对边距（比直接用框短边更准）
# ===========================================================================
def measure_size(frame, box):   #frame：整张图（OpenCV 的 numpy 数组） box是检测框（上下左右）
    x1, y1, x2, y2 = box    #box 是 4 个数的元组，元组解包成 4 个变量：
    h, w = frame.shape[:2]  #frame 是 numpy 数组，shape 是 (高, 宽, 通道数) 现在的shape(:2)是前两个
    # 稍微扩大一点 ROI 避免二值化时把边缘切掉 
    pad = 5
    x1 = max(0, x1 - pad); y1 = max(0, y1 - pad)    #左 上
    x2 = min(w, x2 + pad); y2 = min(h, y2 + pad)    #右 下
    roi = frame[y1:y2, x1:x2]   #区域图像
    if roi.size == 0:   
        return None

    # 转灰度 + 5×5 高斯：车间灯光的高频噪声先糊掉，二值化边缘才不会碎
    gray = cv2.cvtColor(roi, cv2.COLOR_BGR2GRAY)    #区域转灰度
    gray = cv2.GaussianBlur(gray, (5, 5), 0)    #高斯模糊
    # Otsu 自适应二值化
    # Otsu 自动找阈值（不用写死 127）；INV 让螺母变白、背景变黑，找轮廓才是找螺母
    _, binary = cv2.threshold(gray, 0, 255, cv2.THRESH_BINARY_INV + cv2.THRESH_OTSU)    #_, binary = ...      # 返回两个值 但是第一个值不要
    # 只要最外层轮廓，SIMPLE 只存拐点，省算力
    contours, _ = cv2.findContours(binary, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    if not contours:
        return None
    # 最大轮廓
    c = max(contours, key=cv2.contourArea)
    # minAreaRect 短边 = 对边距像素
    # 最小外接旋转矩形：螺母不管怎么摆，短边就是它的对边距
    rect = cv2.minAreaRect(c)
    (cx, cy), (rw, rh), ang = rect
    af_px = min(rw, rh)
    return af_px

# ===========================================================================
# 识别：纯YOLO分类，不量尺寸
# ===========================================================================
def detect_one(model, frame):
    """
    返回 (spec, ok, dtype, af_mm, box, conf, class_name, is_yellow) 或 None
    直接用YOLO类别分类
    """
    results = model.predict(frame, conf=CONF_THRESHOLD, imgsz=256, verbose=False)  # imgsz 跟训练时一致的尺寸；verbose=False 不刷屏
    if not results:
        return None

    # 只取第一张图的结果（一次只喂一帧）
    boxes = results[0].boxes
    if boxes is None or len(boxes) == 0:
        return None

    best_idx = int(boxes.conf.argmax())  # 一帧里出现多个框，只信分数最高的那颗料
    conf = float(boxes.conf[best_idx])  # 这个框的置信度，如 0.85
    cls_id = int(boxes.cls[best_idx])  # 这个框的类别编号，如 0
    class_name = model.names[cls_id]  # 类别编号 → 类别名，如 "pu_m8"

    # 训练用的类别名（拼音）→ 上位机协议标签；_x 结尾 = 不合格
    LABEL_MAP = {
        "pu_m8":      "M8_f",    "M8_fx":      "M8_f_x",   # 螺母M8 合格/不合格
        "pu_m10":     "M10_f",   "M10_fx":     "M10_f_x",  # 螺母M10 合格/不合格
        "pu_m_m8":    "M8_m",    "M8_mx":      "M8_m_x",   # 螺丝M8 合格/不合格
        "pu_m_m10":   "M10_m",   "M10_mx":     "M10_m_x",  # 螺丝M10 合格/不合格
        "g_red":      "P_R",     "P_Rx":       "P_R_x",    # 红瓶盖 合格/不合格
        "g_blue":     "P_B",     "P_Bx":       "P_B_x",    # 蓝瓶盖 合格/不合格
        "g_yellow":   "P_Y",     "P_Yx":       "P_Y_x",    # 黄瓶盖 合格/不合格
    }
    # 表里没有的类别直接丢掉，免得模型认出的杂物混进协议
    if class_name not in LABEL_MAP:
        return None

    # 框的两个角：xyxy = 左上(x1,y1) + 右下(x2,y2)，单位是画面像素
    x1, y1, x2, y2 = boxes.xyxy[best_idx].tolist()
    # 转成整数：cv2 画框、切片 ROI 只吃整数坐标，浮点会直接报错
    box = (int(x1), int(y1), int(x2), int(y2))

    # 框短边 × K 估 mm：画面显示用它，后面按 mm 分 M8/M10 也用它
    af_px = min(x2 - x1, y2 - y1)  # 短边 = 对边距像素
    af_mm = af_px * K_FACTOR

    # 黄色瓶盖标记为不推出（显示但不投票；ESP32 收到 P_Y 也不动作）
    is_yellow = class_name in ("g_yellow", "P_Yx")

    # 返回 8 个值：标签、是否合格、缺陷类型、估算mm、框、置信度、原始类别名、是否黄盖
    # 注：第 2、3 位目前恒为 True 和 OK，真正的 OK/NG 是靠标签结尾 _x 在主循环里判的
    return (LABEL_MAP[class_name], True, "OK", af_mm, box, conf, LABEL_MAP[class_name], is_yellow)


# ===========================================================================
# 主程序
# ===========================================================================
# 相机候选 index 挨个试，每个再试 MSMF / DSHOW 两种 Windows 后端——
# 有的相机在某个后端下能枚举却出不了图，换后端才正常
def open_camera():
    for idx in CAM_CANDIDATES:
        for backend in (cv2.CAP_MSMF, cv2.CAP_DSHOW):
            cap = cv2.VideoCapture(idx, backend)
            if not cap.isOpened():
                cap.release()
                continue
            # 分辨率固定 1280×720：改分辨率等于改像素基准，K 必须重新标定
            cap.set(cv2.CAP_PROP_FRAME_WIDTH, FRAME_W)
            cap.set(cv2.CAP_PROP_FRAME_HEIGHT, FRAME_H)
            # 读一帧试水：有的后端 open 能成功却出不了图，必须真读到帧才算这个组合可用
            ok, fr = cap.read()
            if ok and fr is not None:
                print("已打开摄像头 index=%d 实际 %dx%d" % (idx, fr.shape[1], fr.shape[0]))
                # 连实际用上的 index 一起返回，后面出错时能知道是哪个口
                return cap, idx
            cap.release()
    # 所有 index 和两种后端都试遍了还打不开，返回 None，主程序提示后退出
    return None, -1


# 画界面：红线=开始收集，蓝线=结束投票；框绿=OK 红=NG；底部是状态机和票数
def draw(frame, det, state="IDLE", votes=None):
    out = frame.copy()
    h, w = out.shape[:2]
    # 两条竖线的像素位置按帧宽算，换分辨率线不会跑位
    sx = int(w * START_LINE_X)
    ex = int(w * END_LINE_X)

    # 红线 = START：料从右往左跨过它，才开始算一颗新料
    # cv2.line(图像, 起点, 终点, 颜色, 线宽)  OpenCV 是 BGR
    cv2.line(out, (sx, 0), (sx, h), (0, 0, 255), 2)
    # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
    cv2.putText(out, "START", (sx - 40, 30), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 0, 255), 2)
    # 蓝线 = END：料跨过它就停止收票、结算并发串口
    # cv2.line(图像, 起点, 终点, 颜色, 线宽)  OpenCV 是 BGR
    cv2.line(out, (ex, 0), (ex, h), (255, 0, 0), 2)
    # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
    cv2.putText(out, "END", (ex - 10, 30), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 0, 0), 2)

    if det is None:
        # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
        cv2.putText(out, "no target", (20, 60),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.8, (100, 100, 100), 2)
    else:
        spec, ok, dtype, af_mm, box, conf, class_name, is_yellow = det
        # 框色就是结论：绿=OK、红=NG，和发给 ESP32 的 OK/NG 同一套口径
        color = (0, 200, 0) if ok else (0, 0, 255)
        x1, y1, x2, y2 = box
        # cv2.rectangle(图像, 左上角, 右下角, 颜色, 线宽)  BGR
        cv2.rectangle(out, (x1, y1), (x2, y2), color, 2)
        # 框上方标“类别名 + 估算mm + 置信度”，现场对着实物就能看出认没认错
        label = "%s %.1fmm (%.2f)" % (class_name, af_mm, conf)
        # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
        cv2.putText(out, label, (x1, max(y1 - 10, 20)),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.7, color, 2)

    # 状态显示
    # 状态配色：灰=IDLE 待机、黄=COLLECTING 攒票、绿=VOTED 已发出
    state_color = {"IDLE": (180, 180, 180), "COLLECTING": (0, 255, 255), "VOTED": (0, 255, 0)}.get(state, (255, 255, 255))
    # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
    cv2.putText(out, "state: %s" % state, (20, h - 20),
                cv2.FONT_HERSHEY_SIMPLEX, 0.7, state_color, 2)
    # 攒票期间把每类票数打在左下角，能看出它是不是在两类之间反复跳
    if votes:
        vote_str = "votes: " + " ".join("%s:%d" % (k, v) for k, v in votes.items())
        # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
        cv2.putText(out, vote_str, (20, h - 50),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 255, 255), 2)

    return out


# 单图模式：跑一次检测就完事，不算区域、不发串口，用来验证模型认不认这颗料
def run_image(model, path):
    # cv2.imread 读不了中文路径，必须 fromfile + imdecode 这一套
    # cv2.imdecode(字节流, 解码方式) → BGR 图；np.fromfile(路径, dtype=uint8) 读原始字节（绕开 imread 不认中文路径）
    img = cv2.imdecode(np.fromfile(path, dtype=np.uint8), cv2.IMREAD_COLOR)
    if img is None:
        print("读不到图片:", path)
        return
    det = detect_one(model, img)
    out = draw(img, det)
    if det:
        spec, ok, dtype, af_mm, box, conf, class_name, is_yellow = det
        print("识别: %s %s %s %.2fmm (%.2f) 类别=%s" %
              (spec, "OK" if ok else "NG", dtype, af_mm, conf, class_name))
    else:
        print("没识别到目标")
    # 结果图存成 原名_yolo.jpg，和原图同目录，方便左右对比
    outp = os.path.splitext(path)[0] + "_yolo.jpg"
    # cv2.imencode(扩展名, 图像) → (成功标志, 字节)，[1].tofile(路径) 写盘
    cv2.imencode(".jpg", out)[1].tofile(outp)
    print("结果图:", outp)


def main():
    global MODEL_PATH
    
    #命令解析 库里的一个类.创建一个对象（参数解析器） 传给构造函数的参数，程序说明文字
    ap = argparse.ArgumentParser(description="灵眼智选 YOLO 视觉识别 V2")
    # 参数：--model 换权重、--image 单图、--port 指定口、--no-serial 只看不发
    # ap.add_argument(参数名, default=默认值, help=-h 说明, action="store_true" 即开关)
    ap.add_argument("--model", default=None, help="YOLO 模型路径 best.pt")
    ap.add_argument("--image", help="单张图片测试")
    ap.add_argument("--port", help="串口号，不填自动找")
    ap.add_argument("--no-serial", action="store_true", help="不发串口")
    # ap.parse_args() →解析器ap用转换方法得到结果给args args，参数按名字挂成 args.model / args.image / args.port / args.no_serial
    args = ap.parse_args()  

    # 命令行优先：带 --model 就覆盖默认路径，且覆盖在下面的存在性检查之前
    if args.model:
        MODEL_PATH = args.model

    # ---- 检查模型 ----
    # 文件头 import 失败时 YOLO 是 None，这里给出 pip 安装命令后直接返回
    if YOLO is None:
        print("=" * 60)
        print("没装 ultralytics。请先运行：")
        print("  D:\\Python\\python.exe -m pip install ultralytics")
        print("=" * 60)
        return
    # 模型不在就把目录里所有 .pt 列出来，省得你去翻 runs 目录
    if not os.path.exists(MODEL_PATH):
        print("=" * 60)
        print("找不到模型文件:", MODEL_PATH)
        print("请把训练好的 best.pt 放到这个目录，或者用 --model 指定路径。")
        print("当前目录下有:")
        for f in os.listdir(_HERE):
            if f.endswith(".pt"):
                print("  ", f)
        print("=" * 60)
        return

    print("[模型] 加载", MODEL_PATH)
    # 第一次加载要几秒（建推理后端），之后每帧只有几十毫秒
    # YOLO(权重路径) → 模型对象（构造时把权重读进内存、建好推理后端）
    model = YOLO(MODEL_PATH)
    print("[模型] 类别:", model.names)
    

    # 单图模式跑完就返回，不进下面的实时循环，也不占摄像头和串口
    if args.image:
        run_image(model, args.image)
        return

    # ---- 实时模式 ----
    # open_camera() → (cap, index)，全打不开返回 (None, -1)
    cap, _ = open_camera()
    if cap is None:
        print("打不开摄像头")
        return

    # 串口是可选件：--no-serial 时一直是 None，后面每次写口前都要判一次
    ser = None
    if not args.no_serial:
        # open_serial(port=口名或 None) → Serial 对象，打不开返回 None
        ser = open_serial(port=args.port)
        if ser is None:
            input("串口未连上，按回车退出...")
            return
        # drain_serial(ser) → 本次丢掉的字节数，0 表示没积压
        drain_serial(ser)   # 清掉打开瞬间积在缓冲里的开机横幅

    print("Q退出 | T标定 | B二值图 | 模型: %s" % os.path.basename(MODEL_PATH))

    # 区域投票状态机：IDLE 等料进画面 → COLLECTING 攒票 → VOTED 已发出、冷却 → IDLE
    state = "IDLE"           # IDLE -> COLLECTING -> VOTED -> IDLE
    votes:dict[str,int] = {}  # {规格号: 次数}
    mm_list = []             # 中间区所有 mm 值，取中位数
    last_af_mm = 0.0  # 最近一帧估算的 mm，标定提示和日志都用它
    calib_mode = False  # 是否在标定模式：第一次按 T 打开，第二次按 T 才算 K
    calib_af_px = 0.0  # 最近一帧的对边距像素，标定时拿它当分母
    show_binary = False  # 按 B 打开的二值图调试窗口，默认关
    no_detect_cnt = 0  # 连续没检测到目标的帧数，下面两个超时判断都靠它
    armed = False   # IDLE 时：必须先看到螺母在开始线右边，才算准备好了
    voted_timer = 0  # VOTED 后倒计时，到 60 帧强制回 IDLE

    # 主循环按帧跑（约 30ms 一帧），没有独立线程，一帧看到什么就处理什么
    while True:
        # 读一帧；读失败通常是相机被拔或被别的程序抢走，直接跳出循环走清理
        # cap.read() → (是否读到, 帧图像)；失败时帧为 None，别直接往下用
        ok, frame = cap.read()
        if not ok or frame is None:
            break

        drain_serial(ser)   # 每帧读掉 ESP32 回传的日志，防止 COM22 接收缓冲堆满

        # 宽高每帧重取：相机偶尔会自己改分辨率，别用启动时的旧值
        h, w = frame.shape[:2]
        # 两条线的像素坐标，跟着实际帧宽算
        sx = w * START_LINE_X
        ex = w * END_LINE_X

        # 每帧只推理一次，结果给状态机和画面共用
        # detect_one(模型, 帧) → 8 元组；没检测到或类别不在 LABEL_MAP 里返回 None
        det = detect_one(model, frame)

        # 取螺母中心点 x
        # 中心点默认 None：没有检测结果时，状态机里所有 cx 判断都不成立
        cx = None
        if det:
            no_detect_cnt = 0
            spec, is_ok, dtype, af_mm, box, conf, class_name, is_yellow = det
            x1, y1, x2, y2 = box
            cx = (x1 + x2) / 2  # 用框中心的 x 判位置：料只在画面里横向移动
            last_af_mm = af_mm  # 记住最新 mm，画面提示和标定都用这个值
            # 标定用和实际测量同一个值
            # measure_size(帧, 框) → 对边距像素；ROI 为空或找不到轮廓返回 None
            af_px = measure_size(frame, box)
            # 二值化失败（反光/遮挡）就退回框短边，别让标定断粮
            if af_px is None or af_px < 5:
                af_px = min(x2 - x1, y2 - y1)
            calib_af_px = af_px  # 标定就用这一帧的像素值，和画面显示的是同一个数

            # 黄色瓶盖也参与投票（ESP32端不推推杆）
            # if is_yellow:
            #     cx = None

            # 状态机
            # 准备逻辑：必须先在开始线右边看到它、再看着它跨过红线，才算新进来一颗；
            # 否则画面里本来就有料，会被反复计数
            if state == "IDLE":
                if cx is not None and cx > sx:
                    armed = True
                elif cx is not None and armed and cx < sx:
                    armed = False
                    state = "COLLECTING"
                    votes = {}
                    mm_list = []
                    print("[区域] 进入采集区: %s" % spec)
            elif state == "COLLECTING" and cx is not None:
                votes[spec] = votes.get(spec, 0) + 1  # 给当前类别记一票
                mm_list.append(af_mm)
                # 跨过结束线 = 这一颗走完了，开始结算
                if cx < ex:
                    # 票数太少说明只是擦边（料没真正走完），弃掉重来
                    if len(mm_list) < 10:
                        print("[区域] 帧数太少(%d)，放弃" % len(mm_list))
                        state = "IDLE"
                    else:
                        # 瓶盖（P_开头）直接用多数票，不走mm判断
                        p_votes = {k: v for k, v in votes.items() if k.startswith("P_")}
                        if p_votes:
                            p_max = max(p_votes, key=lambda k: p_votes[k])
                            if p_votes[p_max] >= sum(v for k, v in votes.items() if not k.startswith("P_")):
                                mm_list.sort()
                                med_mm = mm_list[len(mm_list) // 2]
                                # 瓶盖的标签直接用票最多的那个（P_R/P_B/P_Y，带 _x 就是不合格版）
                                win_label = p_max
                                # 合格与否只看标签结尾：带 _x 判 NG，这是 LABEL_MAP 里定死的规则
                                is_ok = not win_label.endswith("_x")
                                # 拼协议帧 #标签,OK/NG,mm，ESP32 的 uart_poll 按行解析
                                line = format_frame(win_label, is_ok, med_mm)
                                print("[投票] %s 票数=%s 共%d帧 -> %s" %
                                      (win_label, votes, len(mm_list), line))
                                # 串口可能中途掉线，写失败只打印、不中断分拣
                                if ser is not None:
                                    try:
                                        # ser.write(字节) 塞进发送缓冲；ser.flush() 等它真正发完
                                        ser.write((line + "\n").encode("ascii"))
                                        ser.flush()
                                    except Exception as e:
                                        print("[串口] 发送失败:", e)
                                # 进冷却：等这颗料彻底离开画面再回 IDLE，防止同一颗被结算两次
                                state = "VOTED"
                                armed = False
                                votes = {}
                                mm_list = []
                                no_detect_cnt = 0
                                continue
                        # 投票判螺母/螺丝：先按票数定 f/m，再按中位 mm 定 M8/M10；中位数抗单帧抖动
                        mm_list.sort()
                        med_mm = mm_list[len(mm_list) // 2]
                        # 把所有带 _x 的票加起来 = 判成不合格的帧数
                        bad = sum(v for k, v in votes.items() if k.endswith("_x"))
                        # 20 帧以上判不合格才打 _x，防止一两帧误判把好料打成 NG
                        suffix = "_x" if bad >= 20 else ""
                        # 按标签里的 _f/_m 累计票数：_f=螺母，_m=螺丝（带螺纹）
                        f_votes = sum(v for k, v in votes.items() if "_f" in k)
                        m_votes = sum(v for k, v in votes.items() if "_m" in k)
                        # 票多的那类获胜；相等时判螺丝（> 是严格大于，平票落到 else）
                        kind = "f" if f_votes > m_votes else "m"
                        # 螺母/螺丝按 mm 分档：M8 对边距≈13mm、M10≈16mm，16.0 这段边界交给票数兜底
                        if kind == "f":
                            m8_total = sum(v for k, v in votes.items() if k.startswith("M8"))
                            m10_total = sum(v for k, v in votes.items() if k.startswith("M10"))
                            # 分档阈值：≥19.8 直接判 M10（标定偏大时也不会掉到 M8）
                            if med_mm >= 19.8:
                                base = "M10"
                            # 16.0~19.8 是模糊区，按模型自己的 M8/M10 票数兜底
                            elif med_mm >= 16.0:
                                base = "M8" if m8_total >= m10_total else "M10"
                            # 12.0~16.0 判 M10：这段和 M8 标称 13mm 有重叠，实测时留意落到哪档
                            elif med_mm >= 12.0:
                                base = "M10"
                            else:
                                base = "M8"
                        else:
                            # 螺丝只用 14.0 一个阈值分 M8/M10
                            base = "M10" if med_mm >= 14.0 else "M8"
                        # 拼最终标签：base + kind + suffix，如 M8_f 加 _x = M8_f_x
                        win_label = "%s_%s%s" % (base, kind, suffix)
                        is_ok = not win_label.endswith("_x")
                        line = format_frame(win_label, is_ok, med_mm)
                        print("[投票] %s 票数=%s 共%d帧 -> %s" %
                              (win_label, votes, len(mm_list), line))
                        if ser is not None:
                            try:
                                ser.write((line + "\n").encode("ascii"))
                                ser.flush()
                            except Exception as e:
                                print("[串口] 发送失败:", e)
                        state = "VOTED"
                        voted_timer = 0
        else:
            # 空帧计数，后面两个超时判断都靠它
            no_detect_cnt += 1

        # VOTED 硬超时：60 帧（约2秒）后强制回 IDLE，不管有没有检测到螺母
        if state == "VOTED":
            voted_timer += 1
            # 两个出口：攒满 60 帧（约 2 秒）或连续 10 帧空画面，任一满足就回 IDLE
            if voted_timer >= 60 or no_detect_cnt >= 10:
                state = "IDLE"
                armed = False
                votes = {}
                mm_list = []

        # COLLECTING 超时：连续15帧没检测到螺母，说明螺母走过了，直接投票
        if state == "COLLECTING" and no_detect_cnt >= 15:
            # 料没跨线就消失（走出画面或被拿走），票够多也照常结算，不然这颗就丢了
            if len(mm_list) >= 10:
                mm_list.sort()
                med_mm = mm_list[len(mm_list) // 2]
                # 瓶盖（P_开头）直接用多数票
                p_votes = {k: v for k, v in votes.items() if k.startswith("P_")}
                # 先假设没有瓶盖票；只有压过螺母/螺丝票才采用
                p_max = None
                if p_votes:
                    p_max = max(p_votes, key=lambda k: p_votes[k])
                    if p_votes[p_max] < sum(v for k, v in votes.items() if not k.startswith("P_")):
                        p_max = None
                # 瓶盖票占多数：按瓶盖结算，同样看标签结尾判 OK/NG
                if p_max:
                    win_label = p_max
                    is_ok = not win_label.endswith("_x")
                    line = format_frame(win_label, is_ok, med_mm)
                    print("[投票] (走过画面) %s 票数=%s 共%d帧 -> %s" %
                          (win_label, votes, len(mm_list), line))
                    if ser is not None:
                        try:
                            ser.write((line + "\n").encode("ascii"))
                            ser.flush()
                        except Exception as e:
                            print("[串口] 发送失败:", e)
                    state = "VOTED"
                else:
                    # 瓶盖没赢 → 按螺母/螺丝那套：mm 分档 + _x 票数判 NG
                    bad = sum(v for k, v in votes.items() if k.endswith("_x"))
                    suffix = "_x" if bad >= 20 else ""
                    f_votes = sum(v for k, v in votes.items() if "_f" in k)
                    m_votes = sum(v for k, v in votes.items() if "_m" in k)
                    kind = "f" if f_votes > m_votes else "m"
                    if kind == "f":
                        m8_total = sum(v for k, v in votes.items() if k.startswith("M8"))
                        m10_total = sum(v for k, v in votes.items() if k.startswith("M10"))
                        if med_mm >= 19.8:
                            base = "M10"
                        elif med_mm >= 16.0:
                            base = "M8" if m8_total >= m10_total else "M10"
                        elif med_mm >= 12.0:
                            base = "M10"
                        else:
                            base = "M8"
                    else:
                        base = "M10" if med_mm >= 14.0 else "M8"
                    # 超时结算和跨线结算用同一套拼标签规则，保证两条路径口径一致
                    win_label = "%s_%s%s" % (base, kind, suffix)
                    is_ok = not win_label.endswith("_x")
                    line = format_frame(win_label, is_ok, med_mm)
                    print("[投票] (走过画面) %s 票数=%s 共%d帧 -> %s" %
                          (win_label, votes, len(mm_list), line))
                    if ser is not None:
                        try:
                            ser.write((line + "\n").encode("ascii"))
                            ser.flush()
                        except Exception as e:
                            print("[串口] 发送失败:", e)
                    state = "VOTED"
                voted_timer = 0  # 重新开始算 VOTED 冷却，否则下一帧就被判回 IDLE
            else:
                print("[区域] 走过画面但帧数太少(%d)，放弃" % len(mm_list))
                state = "IDLE"
                armed = False

        # 每帧重画：检测框 + 两条区域线 + 状态 + 当前票数
        vis = draw(frame, det, state=state, votes=votes if state == "COLLECTING" else None)
        # 标定模式在画面底部常驻提示当前像素值和操作步骤，免得忘了按第二次 T
        if calib_mode:
            # cv2.putText(图像, 文字, 左下角位置, 字体, 字号, 颜色, 线宽)
            cv2.putText(vis, "CALIB: 放已知螺母, 输入实际mm后按回车 (当前px=%.0f)" % calib_af_px,
                        (20, h - 80), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 0, 255), 2)
        # 窗口名写死，退出时按同一个名字销毁
        # cv2.imshow(窗口名, 图像) 只登记不阻塞，刷新靠 waitKey
        cv2.imshow("Nut YOLO V2__Smart Eyes", vis)

        # 二值图调试窗口
        # 按 B 才弹的二值图：看框内 ROI 二值化后料是否完整，判断对边距取得准不准
        if show_binary and det:
            spec, is_ok, dtype, af_mm, box, conf, class_name, is_yellow = det
            x1, y1, x2, y2 = box
            # ROI 四周各扩 5 像素，避免框正好切在边缘把料切掉
            roi = frame[max(0,y1-5):min(h,y2+5), max(0,x1-5):min(w,x2+5)]
            # 框超出画面时 ROI 是空的，直接跳过，别让后面的 imshow 报错
            if roi.size > 0:
                # 和 measure_size 里同一套预处理，保证调试窗口看到的和实际量的是同一份
                # cv2.cvtColor(图像, 转换码) → 同尺寸灰度图
                gray = cv2.cvtColor(roi, cv2.COLOR_BGR2GRAY)
                gray = cv2.GaussianBlur(gray, (5, 5), 0)
                # cv2.threshold(灰度, 阈值, 最大值, 方式) → (用到的阈值, 二值图)；_ 丢掉阈值
                _, binary = cv2.threshold(gray, 0, 255, cv2.THRESH_BINARY_INV + cv2.THRESH_OTSU)
                # 这个窗口纯给人看，不参与任何判定
                cv2.imshow("binary", binary)
        else:
            try:
                # cv2.destroyWindow(窗口名) 只关这一个窗口
                cv2.destroyWindow("binary")
            except Exception:
                pass

        # 每帧只等 1ms：窗口必须有焦点才收得到键，按键前先用鼠标点一下画面
        # cv2.waitKey(毫秒) → 键码，没按返回 -1
        key = cv2.waitKey(1) & 0xFF  # 等 1ms 收键，& 0xFF 只取低 8 位
        # Q 或 ESC 退出，跳到循环外做清理
        if key == ord("q") or key == 27:
            break
        # B 切换二值图窗口
        elif key == ord("b"):
            show_binary = not show_binary
            print("[调试] 二值图显示:", "开" if show_binary else "关")
        # T 分两段：第一次进标定模式，第二次才真正算 K 并存盘
        elif key == ord("t"):
            calib_mode = not calib_mode
            # 第一次按 T 只是进入模式，此时还没算出 K，先提示摆件
            if calib_mode:
                print("[标定] 放一颗已知尺寸的螺母在画面中央，等它被框出来后再按 T")
            else:
                # 没框住就别算：像素太小除出来的 K 会离谱，保持标定模式等重新摆
                if calib_af_px < 5:
                    print("[标定] 没识别到螺母，先放好螺母等框出来再标定")
                    calib_mode = True
                    continue
                # 标定：K = 实际 mm / 像素，算完立刻存盘，下次开机直接用
                # 这里会阻塞主循环等输入，标定期间画面停止刷新是正常的
                mm = input("[标定] 这颗螺母实际对边距 mm 是多少？(M8=13.0, M10=16.0): ")
                try:
                    mm_val = float(mm)
                    # K 单位是 mm/像素：实际毫米除以像素数，越小说明每像素代表的实物越小
                    new_k = mm_val / calib_af_px
                    # 先更新内存里的全局值，本次运行立即生效；再写文件留给下次开机
                    K_FACTOR = new_k
                    save_k(new_k)
                    print("[标定] 新 K=%.4f, 当前测出 %.1fmm" % (new_k, calib_af_px * new_k))
                # 输入不是数字只提示，不写文件，K 保持原值
                except ValueError:
                    print("[标定] 输入不是数字")

    # 退出清理：相机、串口、窗口都要放掉，否则下次运行抢不到 COM22
    # cap.release() 释放摄像头句柄
    cap.release()
    if ser is not None:
        ser.close()
    # cv2.destroyAllWindows() 关掉全部窗口，残留窗口会一直吃事件
    cv2.destroyAllWindows()


# 只有直接运行才进 main("__main__")；被 import 时("eyes_1_V2")不会执行，方便复用 detect_one
if __name__ == "__main__":
    main()
