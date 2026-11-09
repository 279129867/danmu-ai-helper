# -*- coding: utf-8 -*-
"""把上传的桌宠参考图抠成透明底 PNG（本地 grabCut 分割）"""
import urllib.request
import numpy as np
import cv2

URL = "https://aka.doubaocdn.com/s/I0W3w8RU78"
OUT_DIR = r"C:\Users\Administrator\Doubao\chats\2026-11-07\new-chat\DanmuAiHelper\tools"
SRC = OUT_DIR + r"\pet_src.png"
CHECK = OUT_DIR + r"\pet_check.png"

req = urllib.request.Request(URL, headers={"User-Agent": "Mozilla/5.0"})
with urllib.request.urlopen(req, timeout=30) as r:
    raw = r.read()
with open(SRC, "wb") as f:
    f.write(raw)
print("downloaded", len(raw))

img = cv2.imdecode(np.frombuffer(raw, np.uint8), cv2.IMREAD_COLOR)
h, w = img.shape[:2]
print("size", w, h)

# 右下角有 00:15 水印，先裁掉底部一条
cut_bottom = 84
img = img[: h - cut_bottom, :, :]
h, w = img.shape[:2]

mask = np.zeros(img.shape[:2], np.uint8)
bgd = np.zeros((1, 65), np.float64)
fgd = np.zeros((1, 65), np.float64)
# 主体大致占满画面，给它一个略内缩的矩形做初始化
rect = (18, 26, w - 36, h - 30)
cv2.grabCut(img, mask, rect, bgd, fgd, 6, cv2.GC_INIT_WITH_RECT)

alpha = np.where((mask == cv2.GC_FGD) | (mask == cv2.GC_PR_FGD), 255, 0).astype(np.uint8)
# 填小洞 + 平滑边缘
kernel = np.ones((5, 5), np.uint8)
alpha = cv2.morphologyEx(alpha, cv2.MORPH_CLOSE, kernel, iterations=2)
alpha = cv2.morphologyEx(alpha, cv2.MORPH_OPEN, kernel, iterations=1)
alpha = cv2.GaussianBlur(alpha, (5, 5), 0)
# 二值化回来再羽化 1px
alpha = np.where(alpha > 120, 255, 0).astype(np.uint8)
alpha = cv2.GaussianBlur(alpha, (3, 3), 0)

# 只保留最大的连通块，去掉散落的背景碎片
num, labels, stats, _ = cv2.connectedComponentsWithStats((alpha > 128).astype(np.uint8), 8)
if num > 1:
    idx = 1 + int(np.argmax(stats[1:, cv2.CC_STAT_AREA]))
    keep = (labels == idx).astype(np.uint8) * 255
    alpha = np.minimum(alpha, cv2.GaussianBlur(keep, (5, 5), 0) if keep.sum() else alpha)

ys, xs = np.where(alpha > 8)
x0, x1, y0, y1 = xs.min(), xs.max(), ys.min(), ys.max()
img = img[y0:y1 + 1, x0:x1 + 1]
alpha = alpha[y0:y1 + 1, x0:x1 + 1]
print("bbox", x1 - x0 + 1, y1 - y0 + 1, "cover", round(float((alpha > 128).mean()) * 100, 1), "%")

bgra = cv2.cvtColor(img, cv2.COLOR_BGR2BGRA)
bgra[:, :, 3] = alpha

# 缩到高度 460，桌宠够用
target_h = 460
scale = target_h / bgra.shape[0]
nw = int(bgra.shape[1] * scale)
bgra = cv2.resize(bgra, (nw, target_h), interpolation=cv2.INTER_AREA)

# 底部是硬切开的，加一层渐隐，看起来像自然收尾而不是被裁掉
fade = int(target_h * 0.09)
for i in range(fade):
    row = target_h - fade + i
    k = i / float(fade - 1) if fade > 1 else 1.0
    bgra[row, :, 3] = (bgra[row, :, 3].astype(np.float32) * k).astype(np.uint8)

ok, buf = cv2.imencode(".png", bgra, [cv2.IMWRITE_PNG_COMPRESSION, 9])
pet_path = OUT_DIR + r"\pet.png"
with open(pet_path, "wb") as f:
    f.write(buf.tobytes())
print("pet.png", nw, target_h, len(buf.tobytes()), "bytes")

# 棋盘底预览，人眼验一下边缘
checker = np.zeros((target_h, nw, 3), np.uint8)
step = 16
for y in range(0, target_h, step):
    for x in range(0, nw, step):
        c = 200 if ((x // step + y // step) % 2 == 0) else 140
        checker[y:y + step, x:x + step] = c
fg = bgra[:, :, :3].astype(np.float32)
a = (bgra[:, :, 3:4].astype(np.float32) / 255.0)
comp = fg * a + checker.astype(np.float32) * (1 - a)
cv2.imwrite(CHECK, comp.astype(np.uint8))
print("check", CHECK)
