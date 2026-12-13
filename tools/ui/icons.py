#!/usr/bin/env python3
"""Zdroj vektorových ikon 1.6 (viewport 24×24). Generuje res/drawable/ic_*.xml a slouží i makete rozhraní.

Použití: python3 tools/ui/icons.py   (z kořene projektu)
Každá ikona = seznam cest (path, styl). Styl: fill / stroke / width / alpha / evenodd.
"""
import os

def circle(cx, cy, r):
    return f"M{cx - r},{cy}a{r},{r} 0 1,0 {2 * r},0a{r},{r} 0 1,0 {-2 * r},0z"

def rrect(x, y, w, h, r):
    return (f"M{x + r},{y}h{w - 2 * r}a{r},{r} 0 0 1 {r},{r}v{h - 2 * r}a{r},{r} 0 0 1 {-r},{r}"
            f"h{-(w - 2 * r)}a{r},{r} 0 0 1 {-r},{-r}v{-(h - 2 * r)}a{r},{r} 0 0 1 {r},{-r}z")

def sq(x, y, s):
    return f"M{x},{y}h{s}v{s}h{-s}z"

FACE_OVAL = "M12,3.2c-3.9,0 -6.4,3.3 -6.4,7.8s2.5,10 6.4,10 6.4,-5.5 6.4,-10 -2.5,-7.8 -6.4,-7.8z"

ICONS = {
    "ic_mode_blur": [
        (circle(12, 12, 9.5), dict(alpha=0.22)),
        (circle(12, 12, 6.5), dict(alpha=0.5)),
        (circle(12, 12, 3.2), dict()),
    ],
    "ic_mode_pixelate": [
        (sq(3, 3, 5.5) + sq(9.25, 9.25, 5.5) + sq(15.5, 15.5, 5.5), dict()),
        (sq(9.25, 3, 5.5) + sq(15.5, 3, 5.5) + sq(15.5, 9.25, 5.5) + sq(3, 9.25, 5.5) + sq(3, 15.5, 5.5) + sq(9.25, 15.5, 5.5), dict(alpha=0.4)),
    ],
    "ic_mode_blackout": [
        (rrect(3.5, 3.5, 17, 17, 3), dict()),
    ],
    "ic_mode_eye_bar": [
        (FACE_OVAL, dict(fill=None, stroke=True, width=1.7)),
        (rrect(4, 9, 16, 5, 1.2), dict()),
    ],
    "ic_mode_color": [
        ("M12,2.8C12,2.8 5.6,9.6 5.6,14.2a6.4,6.4 0 0 0 12.8,0C18.4,9.6 12,2.8 12,2.8z", dict()),
    ],
    "ic_mode_oval": [
        ("M12,3a6.8,9 0 1,0 0.001,0z", dict(fill=None, stroke=True, width=1.8)),
        ("M12,6.5a4.2,5.5 0 1,0 0.001,0z", dict(alpha=0.35)),
    ],
    "ic_mode_emoji": [
        (circle(12, 12, 9), dict(fill=None, stroke=True, width=1.8)),
        (circle(9, 10, 1.3) + circle(15, 10, 1.3), dict()),
        ("M8,14.4c1,1.9 2.4,2.7 4,2.7s3,-0.8 4,-2.7", dict(fill=None, stroke=True, width=1.8, cap="round")),
    ],
    "ic_mode_mask": [
        ("M4,5.8C4,4.8 4.8,4 5.8,4h12.4c1,0 1.8,0.8 1.8,1.8V11c0,5 -3.6,9 -8,9s-8,-4 -8,-9z"
         "M6.4,9.6a2.2,1.4 0 1,0 4.4,0a2.2,1.4 0 1,0 -4.4,0z"
         "M13.2,9.6a2.2,1.4 0 1,0 4.4,0a2.2,1.4 0 1,0 -4.4,0z"
         "M9,14.6c0.8,1.4 1.8,2 3,2s2.2,-0.6 3,-2c-1,0.3 -2,0.5 -3,0.5s-2,-0.2 -3,-0.5z", dict(evenodd=True)),
    ],
    "ic_mode_glitch": [
        (rrect(3, 4, 11, 3.6, 0.8) + rrect(5, 15.6, 11, 3.6, 0.8), dict()),
        (rrect(9, 9.8, 12, 3.6, 0.8) + rrect(16.5, 4, 4.5, 3.6, 0.8), dict(alpha=0.55)),
    ],
    "ic_mode_none": [
        (circle(12, 12, 8.6), dict(fill=None, stroke=True, width=2)),
        ("M6,6L18,18", dict(fill=None, stroke=True, width=2, cap="round")),
    ],
    "ic_sync": [
        ("M12,4V1L8,5l4,4V6c3.31,0 6,2.69 6,6 0,1.01 -0.25,1.97 -0.7,2.8l1.46,1.46C19.54,15.03 20,13.57 20,12c0,-4.42 -3.58,-8 -8,-8zM12,18c-3.31,0 -6,-2.69 -6,-6 0,-1.01 0.25,-1.97 0.7,-2.8L5.24,7.74C4.46,8.97 4,10.43 4,12c0,4.42 3.58,8 8,8v3l4,-4 -4,-4v3z", dict()),
    ],
    "ic_settings": [
        ("M19.2,9.5 L22.0,9.8 L22.0,14.2 L19.2,14.5 L18.8,15.3 L20.6,17.5 L17.5,20.6 L15.3,18.8 L14.5,19.2 L14.2,22.0 L9.8,22.0 L9.5,19.2 L8.7,18.8 L6.5,20.6 L3.4,17.5 L5.2,15.3 L4.8,14.5 L2.0,14.2 L2.0,9.8 L4.8,9.5 L5.2,8.7 L3.4,6.5 L6.5,3.4 L8.7,5.2 L9.5,4.8 L9.8,2.0 L14.2,2.0 L14.5,4.8 L15.3,5.2 L17.5,3.4 L20.6,6.5 L18.8,8.7zM8.9,12a3.1,3.1 0 1,0 6.2,0a3.1,3.1 0 1,0 -6.2,0z", dict(evenodd=True)),
    ],
    "ic_person": [
        ("M12,12c2.21,0 4,-1.79 4,-4s-1.79,-4 -4,-4 -4,1.79 -4,4 1.79,4 4,4zM12,14c-2.67,0 -8,1.34 -8,4v2h16v-2c0,-2.66 -5.33,-4 -8,-4z", dict()),
    ],
    "ic_video_library": [
        (rrect(3.2, 5, 17.6, 14, 2.2), dict(fill=None, stroke=True, width=1.8)),
        ("M10,9.2v5.6l4.8,-2.8z", dict()),
    ],
    "ic_refresh": [
        ("M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z", dict()),
    ],
    "ic_text_fields": [
        ("M2.5,4v3h5v12h3V7h5V4h-13zM21.5,9h-9v3h3v7h3v-7h3V9z", dict()),
    ],
}

def android_xml(paths, size=24):
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           f'    android:width="{size}dp"', f'    android:height="{size}dp"',
           '    android:viewportWidth="24"', '    android:viewportHeight="24">']
    for d, st in paths:
        color = st.get("color", "#FFFFFFFF").replace("#", "#FF") if len(st.get("color", "#FFFFFFFF")) == 7 else st.get("color", "#FFFFFFFF")
        out.append("    <path")
        if st.get("stroke"):
            out.append('        android:fillColor="#00000000"')
            out.append(f'        android:strokeColor="{color}"')
            out.append(f'        android:strokeWidth="{st.get("width", 2)}"')
            out.append(f'        android:strokeLineCap="{st.get("cap", "butt")}"')
            out.append('        android:strokeLineJoin="round"')
            if st.get("alpha") is not None:
                out.append(f'        android:strokeAlpha="{st["alpha"]}"')
        else:
            out.append(f'        android:fillColor="{color}"')
            if st.get("alpha") is not None:
                out.append(f'        android:fillAlpha="{st["alpha"]}"')
            if st.get("evenodd"):
                out.append('        android:fillType="evenOdd"')
        out.append(f'        android:pathData="{d}" />')
    out.append("</vector>")
    return "\n".join(out) + "\n"

def svg_group(name, x, y, size, color="#FFFFFF", opacity=1.0):
    """SVG <g> s ikonou na (x, y) o velikosti size (pro makety)."""
    s = size / 24.0
    parts = [f'<g transform="translate({x},{y}) scale({s})" opacity="{opacity}">']
    for d, st in ICONS[name]:
        c = color if "color" not in st else st["color"]
        a = st.get("alpha", 1.0)
        if st.get("stroke"):
            parts.append(f'<path d="{d}" fill="none" stroke="{c}" stroke-width="{st.get("width", 2)}" '
                         f'stroke-linecap="{st.get("cap", "butt")}" stroke-linejoin="round" stroke-opacity="{a}"/>')
        else:
            rule = "evenodd" if st.get("evenodd") else "nonzero"
            parts.append(f'<path d="{d}" fill="{c}" fill-opacity="{a}" fill-rule="{rule}"/>')
    parts.append("</g>")
    return "".join(parts)

if __name__ == "__main__":
    root = os.path.join(os.path.dirname(__file__), "..", "..", "app", "src", "main", "res", "drawable")
    for name, paths in ICONS.items():
        with open(os.path.join(root, name + ".xml"), "w") as f:
            f.write(android_xml(paths))
    print(len(ICONS), "ikon zapsáno")
