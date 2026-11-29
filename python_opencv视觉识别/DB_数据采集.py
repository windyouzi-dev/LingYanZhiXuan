# -*- coding: utf-8 -*-
"""
灵眼智选 · 数据采集工具
========================
按 G 拍照，自动存到 D:\yolo\data\images\
按 R 设置裁剪范围（上下左右像素）
按 Q 退出
"""

import os
import cv2

# ============ 配置 ============
SAVE_DIR = r"D:\yolo\data\images"
CAM_CANDIDATES = [1, 2, 3]
FRAME_W, FRAME_H = 1280, 720


# ============ 打开摄像头 ============
def open_camera():
    for idx in CAM_CANDIDATES:
        for backend in (cv2.CAP_MSMF, cv2.CAP_DSHOW):
            cap = cv2.VideoCapture(idx, backend)
            if not cap.isOpened():
                cap.release()
                continue
            cap.set(cv2.CAP_PROP_FRAME_WIDTH, FRAME_W)
            cap.set(cv2.CAP_PROP_FRAME_HEIGHT, FRAME_H)
            ok, fr = cap.read()
            if ok and fr is not None:
                print("已打开摄像头 index=%d 实际 %dx%d" % (idx, fr.shape[1], fr.shape[0]))
                return cap
            cap.release()
    return None


def next_index():
    """找下一个没用过的编号，不覆盖已有照片"""
    i = 1
    while os.path.exists(os.path.join(SAVE_DIR, "img_%04d.jpg" % i)):
        i += 1
    return i


def main():
    os.makedirs(SAVE_DIR, exist_ok=True)
    cap = open_camera()
    if cap is None:
        print("打不开摄像头")
        input("按回车退出...")
        return

    crop = None  # (top, bottom, left, right) 像素
    input_mode = False
    input_buf = ""
    n_taken = 0
    idx = next_index()

    print("=" * 50)
    print("拍照工具")
    print("  G = 拍照")
    print("  Backspace = 删除最近一张")
    print("  R = 设置裁剪范围（输入 上 下 左 右，空格分开）")
    print("  Q = 退出")
    print("保存目录:", SAVE_DIR)
    print("=" * 50)

    while True:
        ok, frame = cap.read()
        if not ok or frame is None:
            break

        # 应用裁剪
        if crop is not None:
            top, bottom, left, right = crop
            h, w = frame.shape[:2]
            view = frame[top:h - bottom, left:w - right].copy()
        else:
            view = frame.copy()

        # 显示信息
        cv2.putText(view, "G=take  R=crop  Q=quit | saved: %d" % n_taken,
                    (20, 30), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 255, 255), 2)
        cv2.putText(view, "next: img_%04d.jpg | crop=%s" % (idx, crop),
                    (20, 60), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (0, 255, 0), 2)

        # 裁剪输入模式提示
        if input_mode:
            cv2.rectangle(view, (0, 0), (view.shape[1], 50), (0, 0, 0), -1)
            cv2.putText(view, "ROI (top bottom left right): " + input_buf + "_",
                        (20, 35), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 255, 255), 2)

        cv2.imshow("采集", view)
        key = cv2.waitKey(1) & 0xFF

        # 裁剪输入模式
        if input_mode:
            if key == 27:  # Esc 取消
                input_mode = False
                input_buf = ""
            elif key in (13, 10):  # 回车确认
                parts = input_buf.strip().split()
                if len(parts) == 4:
                    try:
                        t, b, l, r = [int(x) for x in parts]
                        crop = (t, b, l, r)
                        print("裁剪已设置:", crop)
                    except ValueError:
                        print("输入不是数字")
                input_mode = False
                input_buf = ""
            elif key == 8:  # 退格
                input_buf = input_buf[:-1]
            elif (ord("0") <= key <= ord("9")) or key == ord(" "):
                input_buf += chr(key)
            continue

        # 正常按键
        if key == ord("q") or key == 27:
            break
        elif key == ord("g"):
            fname = os.path.join(SAVE_DIR, "img_%04d.jpg" % idx)
            cv2.imencode(".jpg", view)[1].tofile(fname)
            print("拍照: img_%04d.jpg  (共 %d 张)" % (idx, n_taken + 1))
            idx += 1
            n_taken += 1
        elif key == 8:  # Backspace = 删除最近一张
            if n_taken > 0:
                idx -= 1
                bad = os.path.join(SAVE_DIR, "img_%04d.jpg" % idx)
                try:
                    os.remove(bad)
                    print("已删除: img_%04d.jpg" % idx)
                except OSError:
                    pass
                n_taken -= 1
            else:
                print("没有可删的照片")
        elif key == ord("r"):
            input_mode = True
            input_buf = ""

    cap.release()
    cv2.destroyAllWindows()
    print("结束，共拍 %d 张，存在: %s" % (n_taken, SAVE_DIR))


if __name__ == "__main__":
    main()
