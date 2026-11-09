# -*- coding: utf-8 -*-
"""按 App 里的绘制逻辑出一张效果预览，确认桌宠在深色直播画面上的样子"""
from PIL import Image, ImageDraw, ImageFont

PET = r"C:\Users\Administrator\Doubao\chats\2026-11-07\new-chat\DanmuAiHelper\tools\pet.png"
OUT = r"C:\Users\Administrator\Doubao\chats\2026-11-07\new-chat\DanmuAiHelper\tools\pet_preview.png"

W, H = 380, 560
canvas = Image.new("RGB", (W, H), (24, 26, 32))
d = ImageDraw.Draw(canvas, "RGBA")
font_path = r"C:\Windows\Fonts\msyh.ttc"
f = ImageFont.truetype(font_path, 15)

pet = Image.open(PET).convert("RGBA")
# App 里展开态：窗口 172dp、图高 120dp，这里按 2 倍密度放大到 240px 高做预览底
pet_h = 240
pet_w = int(pet.width * pet_h / pet.height)
pet = pet.resize((pet_w, pet_h), Image.LANCZOS)

# 位置：窗口 344x344 居中靠右，图贴在窗口底部
win_w, win_h = 344, 344
win_x, win_y = (W - win_w) // 2, 120
px = win_x + (win_w - pet_w) // 2
py = win_y + win_h - 4 - pet_h
canvas.paste(pet, (px, py), pet)

# 气泡：两行、深色圆角、底部小尾巴
text = "包吃住，7000到9000"
lines = [text]
pad_x, pad_y, lh = 16, 12, 18
tw = max(d.textlength(l, font=f) for l in lines)
bw, bh = tw + pad_x * 2, lh * len(lines) + pad_y * 2
bx = win_x + (win_w - bw) // 2
by = py - 8 - bh
d.rounded_rectangle([bx, by, bx + bw, by + bh], radius=18, fill=(26, 34, 48, 238))
ty = by + pad_y + 2
for l in lines:
    d.text((bx + (bw - d.textlength(l, font=f)) / 2, ty), l, font=f, fill=(255, 255, 255))
d.polygon([(win_x + win_w / 2 - 8, by + bh), (win_x + win_w / 2 + 8, by + bh),
           (win_x + win_w / 2, by + bh + 10)], fill=(26, 34, 48, 238))

# 红问号（未命中状态）
d.ellipse([px + pet_w - 26, py + 6, px + pet_w - 2, py + 30], fill=(255, 77, 79))
d.text((px + pet_w - 19, py + 7), "?", font=f, fill=(255, 255, 255))

# 模拟直播间背景上的字幕痕迹，说明它是浮在抖音上面的
d.text((20, 20), "（示意：桌宠浮在抖音直播画面上）", font=ImageFont.truetype(font_path, 14), fill=(150, 160, 175))
canvas.save(OUT)
print(OUT, canvas.size)
