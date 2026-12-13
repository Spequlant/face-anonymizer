"""Maketa UI 1.6 (SVG -> PNG). Kresba, ne skutečný snímek obrazovky.
Použití: /tmp/ui_venv/bin/python tools/ui/mockup.py /workspace/FaceAnonymizer-1.6-ui.png"""
import sys, os
sys.path.insert(0, os.path.dirname(__file__))
import icons, cairosvg

OUT = sys.argv[1] if len(sys.argv) > 1 else "FaceAnonymizer-1.6-ui.png"
PW, PH, GAP = 360, 760, 40
W = 4 * PW + 5 * GAP
H = PH + 140
SAND, TEAL_L, RED = "#F4EFE6", "#C7E8F0", "#D32F2F"
GLASS = 'fill="#121C22" fill-opacity="0.70" stroke="#FFFFFF" stroke-opacity="0.15"'
FONT = 'font-family="DejaVu Sans, sans-serif"'
out = []
TITLE = ''
def a(s): out.append(s)
def text(x, y, t, size=13, fill=SAND, weight="normal", anchor="start", op=1):
    a(f'<text x="{x}" y="{y}" {FONT} font-size="{size}" fill="{fill}" font-weight="{weight}" text-anchor="{anchor}" fill-opacity="{op}">{t}</text>')
def icon(n, x, y, s=24, c=SAND): a(icons.svg_group(n, x, y, s, c))

def phone(ox, oy, idx, title, scene=True):
    a(f'<g transform="translate({ox},{oy})">')
    a(f'<defs><clipPath id="c{idx}"><rect width="{PW}" height="{PH}" rx="32"/></clipPath>'
      f'<linearGradient id="bg{idx}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#5E6E73"/><stop offset="1" stop-color="#2B3438"/></linearGradient></defs>')
    a(f'<rect width="{PW}" height="{PH}" rx="32" fill="url(#bg{idx})"/>')
    a(f'<g clip-path="url(#c{idx})">')
    if scene:
        a('<rect y="470" width="360" height="300" fill="#3A4448"/>')
        # postava: tělo + hlava s anonymizací (pixelace)
        a('<ellipse cx="180" cy="560" rx="105" ry="110" fill="#33505C"/>')
        a('<circle cx="180" cy="310" r="72" fill="#C9A184"/>')
        for i in range(6):
            for j in range(6):
                shade = 140 + ((i * 7 + j * 13) % 5) * 14
                a(f'<rect x="{138+i*14}" y="{268+j*14}" width="14" height="14" fill="rgb({shade+40},{shade},{shade-20})"/>')
        a('<rect x="40" y="150" width="70" height="90" fill="#6C8087" opacity="0.5"/>')
    global TITLE
    TITLE = title

def top_bar(x0, rec=False):
    a('<rect x="0" y="0" width="360" height="130" fill="url(#none)" />')
    a('<linearGradient id="st" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#000" stop-opacity="0.55"/><stop offset="1" stop-color="#000" stop-opacity="0"/></linearGradient>')
    a('<rect width="360" height="120" fill="url(#st)"/>')
    text(24, 20, "9:41", 11, "#FFFFFF", "bold")
    # pill
    pw = 150 if rec else 170
    a(f'<rect x="16" y="40" width="{pw}" height="40" rx="20" {GLASS}/>')
    if rec:
        a(f'<circle cx="38" cy="60" r="6" fill="{RED}"/>')
        text(54, 65, "00:42", 14, SAND, "bold")
        text(112, 65, "2 tváře", 12, TEAL_L)
    else:
        text(34, 65, "2 tváře · 28 FPS", 12, SAND)
    # right buttons
    xs = [260, 308] if rec else [212, 260, 308]
    names = ["ic_text_fields", "ic_settings"] if rec else ["ic_text_fields", "ic_sync", "ic_settings"]
    # text chip
    if not rec:
        a('<rect x="188" y="40" width="64" height="40" rx="20" ' + GLASS + '/>')
        icon("ic_text_fields", 198, 48, 24)
        text(226, 65, "SPZ", 11, TEAL_L, "bold")
        for x, n in ((260, "ic_sync"), (308, "ic_settings")):
            a(f'<circle cx="{x+20}" cy="60" r="20" {GLASS}/>'); icon(n, x+8, 48, 24)
    else:
        a('<rect x="170" y="40" width="64" height="40" rx="20" ' + GLASS + '/>')
        icon("ic_text_fields", 180, 48, 24); text(208, 65, "SPZ", 11, TEAL_L, "bold")
        a(f'<circle cx="328" cy="60" r="20" {GLASS}/>'); icon("ic_settings", 316, 48, 24)

MODES = [("ic_mode_blur", "Rozostření"), ("ic_mode_pixelate", "Pixelace"), ("ic_mode_blackout", "Černá"),
         ("ic_mode_eye_bar", "Pruh"), ("ic_mode_color", "Barva"), ("ic_mode_oval", "Ovál")]

def bottom(sel=1, rec=False, video=False):
    y = 410
    a('<linearGradient id="sb" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#000" stop-opacity="0"/><stop offset="1" stop-color="#000" stop-opacity="0.65"/></linearGradient>')
    a(f'<rect y="{y-40}" width="360" height="{PH-y+40}" fill="url(#sb)"/>')
    if not rec:
        # quick card (pixelace: cíl + síla)
        a(f'<rect x="16" y="{y-10}" width="328" height="108" rx="24" {GLASS}/>')
        text(32, y+24, "Cíl", 12, TEAL_L)
        for k, (lab, on) in enumerate((("Oči", False), ("Obličej", True), ("Obě", False))):
            bx = 96 + k * 80
            a(f'<rect x="{bx}" y="{y+4}" width="76" height="32" rx="16" fill="{"#2EC7E8" if on else "none"}" fill-opacity="0.3" stroke="#C7E8F0" stroke-opacity="0.5"/>')
            text(bx + 38, y + 25, lab, 12, SAND, "bold" if on else "normal", "middle")
        text(32, y+72, "Síla", 12, TEAL_L)
        a(f'<rect x="96" y="{y+66}" width="232" height="4" rx="2" fill="#FFFFFF" fill-opacity="0.25"/>')
        a(f'<rect x="96" y="{y+66}" width="140" height="4" rx="2" fill="#7CCBE3"/>')
        a(f'<circle cx="236" cy="{y+68}" r="9" fill="#7CCBE3"/>')
        cy = y + 112
        # carousel
        for k, (ic, lab) in enumerate(MODES[:5]):
            bx = 16 + k * 70
            if k == sel:
                a(f'<rect x="{bx}" y="{cy}" width="64" height="64" rx="20" fill="#C7E8F0" fill-opacity="0.18" stroke="#C7E8F0" stroke-opacity="0.6"/>')
            icon(ic, bx + 20, cy + 8, 24, TEAL_L if k == sel else SAND)
            text(bx + 32, cy + 52, lab, 10, TEAL_L if k == sel else SAND, "bold" if k == sel else "normal", "middle")
        cy2 = cy + 76
    else:
        cy2 = y + 200
    # capture switch
    a(f'<rect x="120" y="{cy2}" width="120" height="30" rx="15" {GLASS}/>')
    on_l = not video
    a(f'<rect x="{124 if on_l else 182}" y="{cy2+3}" width="54" height="24" rx="12" fill="#C7E8F0" fill-opacity="0.25"/>')
    text(151, cy2+20, "Fotka", 11, SAND, "bold" if on_l else "normal", "middle")
    text(209, cy2+20, "Video", 11, SAND, "bold" if not on_l else "normal", "middle")
    sy = cy2 + 82
    for x, n in ((48, "ic_video_library"),):
        a(f'<circle cx="{x}" cy="{sy}" r="24" {GLASS}/>'); icon(n, x-12, sy-12, 24)
    a(f'<circle cx="180" cy="{sy}" r="40" fill="none" stroke="#FFFFFF" stroke-width="5"/>')
    if rec:
        a(f'<rect x="162" y="{sy-18}" width="36" height="36" rx="9" fill="{RED}"/>')
    else:
        a(f'<circle cx="180" cy="{sy}" r="31" fill="{RED if video else "#FFFFFF"}"/>')
    # right: person + refresh
    a(f'<rect x="250" y="{sy-20}" width="96" height="40" rx="20" {GLASS}/>')
    icon("ic_person", 262, sy-12, 24, TEAL_L); text(290, sy+5, "Jen já", 12, SAND)
    if rec:
        pass

def sheet():
    a('<rect width="360" height="760" fill="#000" fill-opacity="0.45"/>')
    y = 170
    a(f'<rect x="0" y="{y}" width="360" height="{PH-y}" rx="28" fill="#10191E"/>')
    a(f'<rect x="156" y="{y+10}" width="48" height="4" rx="2" fill="#8A989E"/>')
    text(24, y+52, "Nastavení", 20, "#E0E6E8", "bold")
    def header(t, yy): text(24, yy, t.upper(), 11, "#7CCBE3", "bold")
    def seg(yy, label, opts, sel, desc=None):
        text(24, yy+20, label, 14, "#E0E6E8")
        x0 = 150
        w = (336 - x0) / len(opts)
        a(f'<rect x="{x0}" y="{yy}" width="{336-x0+0}" height="30" rx="15" fill="none" stroke="#8A989E"/>')
        for k, o in enumerate(opts):
            cx = x0 + w * k
            if k == sel:
                a(f'<rect x="{cx+2}" y="{yy+2}" width="{w-4}" height="26" rx="13" fill="#1F5A70"/>')
            text(cx + w/2, yy+20, o, 11, "#D2E6EC", "bold" if k == sel else "normal", "middle")
        if desc: text(24, yy+46, desc, 11, "#B8C4C9")
    def switch(yy, label, desc, on):
        text(24, yy+16, label, 14, "#E0E6E8"); text(24, yy+34, desc, 11, "#B8C4C9")
        a(f'<rect x="284" y="{yy}" width="52" height="30" rx="15" fill="{"#7CCBE3" if on else "#1B272D"}" stroke="#8A989E" stroke-opacity="{0 if on else 1}"/>')
        a(f'<circle cx="{319 if on else 299}" cy="{yy+15}" r="{12 if on else 8}" fill="{"#00313F" if on else "#8A989E"}"/>')
    yy = y + 78
    header("Záznam", yy); yy += 14
    seg(yy, "Kvalita", ["720p", "1080p"], 0); yy += 52
    seg(yy, "Datový tok", ["Nízký", "Střední", "Vysoký"], 1); yy += 52
    switch(yy, "Zvuk", "Nahrávat i zvuk z mikrofonu", False); yy += 56
    header("Detekce", yy); yy += 14
    seg(yy, "Citlivost", ["Normální", "Vysoká"], 1, "Vysoká najde i profil, ale má víc falešných poplachů"); yy += 70
    switch(yy, "Vyhlazování", "Plynulejší pohyb oblastí", True); yy += 56
    header("Text", yy); yy += 14
    seg(yy, "Text", ["Vyp", "SPZ", "Vše"], 1)

def offline():
    y = 470
    a(f'<rect x="16" y="{y}" width="328" height="112" rx="24" {GLASS}/>')
    a('<rect x="32" y="486" width="80" height="80" rx="16" fill="#5E6E73"/>')
    a('<circle cx="72" cy="518" r="14" fill="#C9A184"/><ellipse cx="72" cy="560" rx="26" ry="16" fill="#33505C"/>')
    text(128, 508, "Zpracovávám video z galerie", 13, SAND, "bold")
    text(128, 532, "42 % · zbývá asi 1:30", 12, TEAL_L)
    a('<rect x="128" y="544" width="196" height="6" rx="3" fill="#FFFFFF" fill-opacity="0.25"/>')
    a('<rect x="128" y="544" width="82" height="6" rx="3" fill="#7CCBE3"/>')
    a('<rect x="248" y="558" width="76" height="0" />')
    text(324, 572, "Zrušit", 12, "#7CCBE3", "bold", "end")

a(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}"><rect width="{W}" height="{H}" fill="#0B1216"/>')
text(GAP, 36, "Face Anonymizer 1.6 – maketa rozhraní (kresba, ne snímek obrazovky)", 18, "#E0E6E8", "bold")
oy = 60
def close():
    a('</g>')
    a(f'<text x="{PW/2}" y="{PH+34}" {FONT} font-size="15" fill="#E0E6E8" text-anchor="middle" font-weight="bold">{TITLE}</text></g>')
# 1 živý náhled
phone(GAP, oy, 1, "Živý náhled · Pixelace · Fotka")
top_bar(0); bottom(sel=1); close()
# 2 nahrávání
phone(2*GAP+PW, oy, 2, "Nahrávání videa")
top_bar(0, rec=True); bottom(rec=True, video=True); close()
# 3 nastavení
phone(3*GAP+2*PW, oy, 3, "Nastavení (BottomSheet)")
top_bar(0); sheet(); close()
# 4 offline
phone(4*GAP+3*PW, oy, 4, "Video z galerie – průběh")
top_bar(0); offline(); close()
a('</svg>')
cairosvg.svg2png(bytestring="".join(out).encode(), write_to=OUT)
print("OK", OUT)
