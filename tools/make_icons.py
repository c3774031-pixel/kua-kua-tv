#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成「夸夸 TV」的菠萝图标与 TV banner（3 倍超采样后再缩小，避免边缘锯齿）。"""
import math
import os
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "app", "src", "main", "res")
S = 3


def blend(a, b, t):
    t = max(0.0, min(1.0, t))
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


def vgrad(size, top, bottom, radius=0):
    w, h = size
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    for y in range(h):
        c = blend(top, bottom, y / float(max(1, h - 1)))
        d.line([(0, y), (w, y)], fill=c + (255,))
    if radius:
        mask = Image.new("L", (w, h), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, w - 1, h - 1), radius=radius, fill=255)
        img.putalpha(mask)
    return img


def draw_pineapple(canvas, cx, cy, scale, draw_highlight=True):
    """在 canvas 上画一只菠萝：cx,cy 是果实中心，scale 为整体倍率。"""
    d = ImageDraw.Draw(canvas)

    # 阴影
    sh = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(sh)
    sd.ellipse((cx - 44 * scale, cy + 34 * scale, cx + 44 * scale, cy + 58 * scale),
               fill=(0, 0, 0, 90))
    sh = sh.filter(__import__("PIL.ImageFilter", fromlist=["GaussianBlur"]).GaussianBlur(9 * scale))
    canvas.alpha_composite(sh)

    bw, bh = 74 * scale, 92 * scale
    body = (cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2)

    # 果身：金黄渐变，单独 mask 便于裁剪菱形网格
    mask = Image.new("L", canvas.size, 0)
    ImageDraw.Draw(mask).ellipse(tuple(int(v) for v in body), fill=255)
    fruit = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    fd = ImageDraw.Draw(fruit)
    for y in range(int(body[1]), int(body[3])):
        t = (y - body[1]) / float(max(1, body[3] - body[1]))
        fd.line([(int(body[0]), y), (int(body[2]), y)],
                fill=blend((255, 216, 92), (245, 156, 24), t) + (255,))
    # 菱形交叉纹
    step = 15 * scale
    x0, y0, x1, y1 = [int(v) for v in body]
    span = x1 - x0 + y1 - y0
    off = 0
    while off < span:
        fd.line([(x0 + off, y0), (x0 + off - (y1 - y0), y1)],
                fill=(206, 124, 16, 110), width=max(1, int(2 * scale)))
        fd.line([(x0 + off, y0), (x0 + off + (y1 - y0), y1)],
                fill=(206, 124, 16, 110), width=max(1, int(2 * scale)))
        off += step
    if draw_highlight:
        fd.ellipse((x0 + 8 * scale, y0 + 8 * scale, x0 + 32 * scale, y0 + 44 * scale),
                   fill=(255, 255, 255, 46))
    fruit.putalpha(Image.composite(fruit.getchannel("A"), Image.new("L", canvas.size, 0), mask))
    canvas.alpha_composite(fruit)

    # 果冠：层叠尖叶，从后往前
    top = cy - bh / 2
    for layer in range(2):
        color = (46, 125, 50) if layer == 0 else (102, 187, 106)
        count = 7
        for i in range(count):
            k = i - (count - 1) / 2.0
            base_x = cx + k * 11 * scale
            tip_x = cx + k * 22 * scale
            tip_y = top - (74 - abs(k) * 10 - layer * 10) * scale
            half = (7 - layer) * scale
            pts = [(base_x - half, top + 6 * scale),
                   (base_x + half, top + 6 * scale),
                   (tip_x, tip_y)]
            d.polygon(pts, fill=color + (255,))
    d.rounded_rectangle((cx - 5 * scale, top - 8 * scale, cx + 5 * scale, top + 14 * scale),
                        radius=3 * scale, fill=(56, 142, 60, 255))


def make_launcher():
    size = 192 * S
    img = vgrad((size, size), (38, 150, 236), (8, 84, 176), radius=44 * S)
    # 玻璃高光
    h = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    hd = ImageDraw.Draw(h)
    hd.ellipse((18 * S, 6 * S, 174 * S, 96 * S), fill=(255, 255, 255, 24))
    img.alpha_composite(h)
    draw_pineapple(img, 96 * S, 112 * S, 0.95 * S)
    img = img.resize((192, 192), Image.LANCZOS)
    out = os.path.join(RES, "mipmap-xxxhdpi", "ic_launcher.png")
    img.save(out)
    print("wrote", out)


def make_banner():
    w, h = 320 * S, 180 * S
    img = vgrad((w, h), (30, 138, 222), (7, 72, 154))
    g = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    gd = ImageDraw.Draw(g)
    gd.ellipse((196 * S, -50 * S, 350 * S, 96 * S), fill=(255, 255, 255, 18))
    gd.ellipse((-40 * S, 110 * S, 110 * S, 250 * S), fill=(255, 255, 255, 14))
    img.alpha_composite(g)
    draw_pineapple(img, 74 * S, 92 * S, 0.68 * S)

    font_path = "/System/Library/Fonts/STHeiti Medium.ttc"
    font = ImageFont.truetype(font_path, 40 * S)
    small = ImageFont.truetype(font_path, 15 * S)
    d = ImageDraw.Draw(img)
    d.text((132 * S, 62 * S), "夸夸 TV", font=font, fill=(255, 255, 255, 255))
    d.text((134 * S, 112 * S), "KUA KUA  TV", font=small, fill=(190, 224, 255, 255))

    img = img.resize((320, 180), Image.LANCZOS)
    out = os.path.join(RES, "drawable", "banner.png")
    img.save(out)
    print("wrote", out)


if __name__ == "__main__":
    make_launcher()
    make_banner()
