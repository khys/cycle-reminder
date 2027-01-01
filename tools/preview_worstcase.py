#!/usr/bin/env python3
"""画面プレビュー生成 (実レイアウトの近似描画)。

通常 (360dp・フォント1.0倍) と最悪ケース (320dp・フォント1.3倍・
ステータスバー込み、明暗両方) を生成し、長いタスク名の折り返しと
チップ・ボタンラベルの収まりを確認する。v1.10 ui-kit 化後の寸法
（FlatTheme: 見出し17sp/本文14sp/ボタン15sp、タスク名18sp、
FlatChip 高さ36dp固定・左右余白14dp、アプリ色 #6A1B9A、暗テーマは
accent を白へ35%寄せ）に合わせた近似。プレビューは寸法確認であり
描画証明ではない。生成したら必ず開いて見ること。

出力: preview/main-360.png（通常）と preview/main-320-font13.png /
preview/main-dark-320-font13.png（最悪ケース明暗。
tests/check-screen-previews.sh が存在を必須にする）
実行: python3 tools/preview_worstcase.py
"""
from PIL import Image, ImageDraw, ImageFont

FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
FONTB = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
BG, CARD, DARK, MUTED, BORDER = (247, 248, 250), (255, 255, 255), (33, 37, 41), (117, 117, 117), (220, 224, 228)
# アプリ色の紫 #6A1B9A（元の色は#00796B（デイリーと同色）だが
# 見分けのため紫#6A1B9Aを採用（2027-01-01ユーザー決定））。
# 主ボタン・「今日」チップ・タイトル印・チェック・入力フォーカスに
# 使う（テーマ色ポリシーB）。
ACCENT = (106, 27, 154)
NAVY = (35, 47, 62)
DANGER = (198, 40, 40)
CHIP_BG = (242, 244, 246)
SECONDARY = (242, 244, 246)
PRIMARY_FG = (255, 255, 255)
STATUS_FG = (247, 248, 250)

LIGHT = dict(BG=(247, 248, 250), CARD=(255, 255, 255), DARK=(33, 37, 41),
             MUTED=(117, 117, 117), BORDER=(220, 224, 228),
             ACCENT=(106, 27, 154), NAVY=(35, 47, 62), DANGER=(198, 40, 40),
             CHIP_BG=(242, 244, 246), SECONDARY=(242, 244, 246),
             PRIMARY_FG=(255, 255, 255), STATUS_FG=(247, 248, 250))
# ui-kit FlatPalettes.Dark。accent は白へ35%寄せ、主ボタン文字は黒側
# （flatOnAccent のコントラスト判定）。状態チップ文字は背景色側。
DARKP = dict(BG=(18, 20, 23), CARD=(28, 31, 36), DARK=(242, 244, 246),
             MUTED=(173, 181, 189), BORDER=(58, 65, 74),
             ACCENT=(158, 109, 189), NAVY=(220, 227, 234),
             DANGER=(255, 138, 128), CHIP_BG=(38, 43, 50),
             SECONDARY=(38, 43, 50), PRIMARY_FG=(0, 0, 0),
             STATUS_FG=(18, 20, 23))


class Canvas:
    """dp 座標で描く。フォントだけ font_scale 倍になる。"""

    def __init__(self, width_dp, font_scale):
        self.w = width_dp * 2  # 2x で描画
        self.font_scale = font_scale
        self.img = Image.new("RGB", (self.w, 6400), BG)
        self.d = ImageDraw.Draw(self.img)

    def px(self, dp):
        return int(dp * 2)

    def font(self, sp, bold=False):
        return ImageFont.truetype(
            FONTB if bold else FONT, int(sp * 2 * self.font_scale))

    def wrap(self, text, f, maxw_px):
        lines, cur = [], ""
        for ch in text:
            if ch == "\n":
                lines.append(cur)
                cur = ""
                continue
            if self.d.textlength(cur + ch, font=f) > maxw_px and cur:
                lines.append(cur)
                cur = ch
            else:
                cur += ch
        if cur:
            lines.append(cur)
        return lines

    def block(self, x_dp, y_dp, text, sp, color, bold, maxw_dp):
        f = self.font(sp, bold)
        y = y_dp
        for line in self.wrap(text, f, self.px(maxw_dp)):
            self.d.text((self.px(x_dp), self.px(y)), line, font=f, fill=color)
            y += sp * self.font_scale * 1.35
        return y

    def card(self, x_dp, y_dp, w_dp, h_dp):
        self.d.rounded_rectangle(
            [self.px(x_dp), self.px(y_dp),
             self.px(x_dp + w_dp), self.px(y_dp + h_dp)],
            radius=22, fill=CARD, outline=BORDER, width=2)

    def button(self, x_dp, y_dp, w_dp, label, primary=False, danger=False):
        h = 48
        fill = ACCENT if primary else SECONDARY
        self.d.rounded_rectangle(
            [self.px(x_dp), self.px(y_dp),
             self.px(x_dp + w_dp), self.px(y_dp + h)],
            radius=18, fill=fill, outline=BORDER, width=2)
        f = self.font(15)
        tw = self.d.textlength(label, font=f)
        assert tw <= self.px(w_dp) - 32, \
            f"button label overflow: {label} {tw}>{self.px(w_dp)}"
        color = PRIMARY_FG if primary else (DANGER if danger else NAVY)
        self.d.text(
            (self.px(x_dp) + (self.px(w_dp) - tw) / 2,
             self.px(y_dp) + (self.px(h) - 15 * 2 * self.font_scale) / 2),
            label, font=f, fill=color)
        return y_dp + h

    def chip(self, x_right_dp, y_dp, label, bg, fg, bold=False):
        f = self.font(13, bold)
        w = self.d.textlength(label, font=f) / 2 + 28  # padding 14dp x2
        h = 36  # FlatChipHeight 固定
        x = x_right_dp - w
        self.d.rounded_rectangle(
            [self.px(x), self.px(y_dp), self.px(x + w), self.px(y_dp + h)],
            radius=int(self.px(h) / 2), fill=bg, outline=BORDER, width=2)
        self.d.text(
            (self.px(x) + 28,
             self.px(y_dp) + (self.px(h) - 13 * 2 * self.font_scale) / 2),
            label, font=f, fill=fg)
        return x, h

    def status_chip(self, x_right_dp, y_dp, label, kind):
        bg = {"overdue": DANGER, "today": ACCENT, "future": CHIP_BG}[kind]
        fg = DARK if kind == "future" else STATUS_FG
        f = self.font(14, True)
        w = self.d.textlength(label, font=f) / 2 + 24
        h = 14 * self.font_scale * 1.35 + 10
        x = x_right_dp - w
        self.d.rounded_rectangle(
            [self.px(x), self.px(y_dp), self.px(x + w), self.px(y_dp + h)],
            radius=int(self.px(h) / 2), fill=bg, outline=BORDER, width=2)
        self.d.text((self.px(x) + 24, self.px(y_dp) + 10),
                    label, font=f, fill=fg)
        return x, h


def begin_layer(c):
    c._layer = Image.new("RGBA", c.img.size, (0, 0, 0, 0))
    c._base_draw = c.d
    c.d = ImageDraw.Draw(c._layer)


def end_layer(c, top, bottom, width_dp):
    c.d = c._base_draw
    c.card(16, top, width_dp - 32, bottom - top)
    c.img.paste(c._layer, (0, 0), c._layer)
    c.d = ImageDraw.Draw(c.img)


def task_card(c, y, name, status, kind, sub):
    width_dp = c.w // 2
    inner_x, inner_w = 32, width_dp - 64
    # 高さを先に測る
    name_lines = c.wrap(name, c.font(18, True), c.px(inner_w - 90))
    name_h = len(name_lines) * 18 * c.font_scale * 1.35
    sub_lines = c.wrap(sub, c.font(13), c.px(inner_w))
    sub_h = len(sub_lines) * 13 * c.font_scale * 1.35
    chip_h = 36
    # FlatChip 4つの合計幅。狭幅・大フォントでは FlowRow で2段に折り返す
    chip_labels = ["完了", "履歴", "編集", "削除"]
    chips_w = sum(c.d.textlength(t, font=c.font(13, t == "完了")) / 2 + 28
                  for t in chip_labels) + 8 * 3
    chip_rows = 1 if chips_w <= inner_w else 2
    h = (14 + max(name_h, 30) + 6 + sub_h + 8
         + chip_rows * chip_h + (chip_rows - 1) * 8 + 14)
    c.card(16, y, width_dp - 32, h)
    yy = y + 14
    c.block(inner_x, yy, name, 18, DARK, True, inner_w - 90)
    c.status_chip(inner_x + inner_w, yy, status, kind)
    yy += max(name_h, 30) + 6
    yy = c.block(inner_x, yy, sub, 13, MUTED, False, inner_w)
    yy += 8
    # 右寄せ FlowRow の近似: 収まらなければ 完了・履歴 / 編集・削除 の2段
    rows = [[("完了", ACCENT, PRIMARY_FG, True), ("履歴", CARD, DARK, False),
             ("編集", CARD, DARK, False), ("削除", CARD, DANGER, False)]]
    if chip_rows == 2:
        rows = [rows[0][:2], rows[0][2:]]
    for row in rows:
        x = inner_x + inner_w
        for label, bg, fg, bold in reversed(row):
            x, _ = c.chip(x, yy, label, bg, fg, bold)
            x -= 8
        assert x >= inner_x - 8, f"task chips overflow: left={x} inner={inner_x}"
        yy += chip_h + 8
    return y + h


def field(c, x, y, w, text, muted=False):
    h = 52
    c.d.rounded_rectangle(
        [c.px(x), c.px(y), c.px(x + w), c.px(y + h)],
        radius=18, fill=CARD, outline=BORDER, width=2)
    f = c.font(15)
    assert c.d.textlength(text, font=f) <= c.px(w) - 40, \
        f"field text overflow: {text}"
    c.d.text((c.px(x) + 28, c.px(y) + (c.px(h) - 15 * 2 * c.font_scale) / 2),
             text, font=f, fill=MUTED if muted else DARK)
    return y + h


def render(width_dp, font_scale, out, dark=False):
    globals().update(DARKP if dark else LIGHT)
    c = Canvas(width_dp, font_scale)
    d = c.d
    # ステータスバー
    d.rectangle([0, 0, c.w, c.px(24)], fill=CARD)
    d.text((c.px(8), c.px(5)), "12:34", font=c.font(11), fill=DARK)
    # ヘッダー
    d.rectangle([0, c.px(24), c.w, c.px(24 + 58)], fill=CARD)
    d.rounded_rectangle(
        [c.px(18), c.px(24 + 14), c.px(23), c.px(24 + 44)],
        radius=6, fill=ACCENT)
    d.text((c.px(35), c.px(24 + 15)), "周期リマインダー",
           font=c.font(21, True), fill=DARK)
    y = 24 + 58 + 14
    y = c.block(16, y, "期限のタスクが 2 件あります（全 3 件）",
                17, DARK, True, width_dp - 32)
    y += 6
    y = task_card(
        c, y, "洗濯機の槽洗浄とフィルター掃除（長いタスク名の折り返し確認）",
        "3日遅れ", "overdue", "目標日 12月29日・前回 11月29日・30日ごと")
    y += 10
    y = task_card(c, y, "爪切り", "今日", "today",
                  "目標日 1月1日・前回 12月18日・14日ごと")
    y += 10
    y = task_card(c, y, "エアコンのフィルター掃除", "あと12日", "future",
                  "目標日 1月13日・前回 なし・90日ごと")
    # 追加カード
    y += 18
    top = y
    inner_x, inner_w = 32, width_dp - 64
    begin_layer(c)
    yy = top + 14
    yy = c.block(inner_x, yy, "タスクを追加", 16, DARK, True, inner_w)
    yy += 10
    yy = field(c, inner_x, yy, inner_w, "タスク名（例：爪切り）", muted=True)
    yy += 12
    yy = c.block(inner_x, yy, "完了日から何日後が次の期限",
                 15, DARK, False, inner_w)
    yy += 6
    field(c, inner_x, yy, 96, "14", muted=True)
    c.block(inner_x + 104, yy + 12, "日後", 15, DARK, False, 60)
    yy += 52 + 12
    yy = c.block(inner_x, yy, "前回やった日", 15, DARK, False, inner_w)
    yy += 6
    yy = field(c, inner_x, yy, inner_w, "2027年1月1日（金）　▼")
    yy += 4
    # チェックボックス＋ラベル
    c.d.rounded_rectangle(
        [c.px(inner_x + 8), c.px(yy + 8), c.px(inner_x + 28), c.px(yy + 28)],
        radius=6, outline=MUTED, width=3, fill=CARD)
    yy = c.block(inner_x + 44, yy + 6,
                 "まだやってない（目標日は今日になります）",
                 14, DARK, False, inner_w - 44)
    yy += 6
    yy = c.button(inner_x, yy, inner_w, "追加", primary=True)
    end_layer(c, top, yy + 14, width_dp)
    y = yy + 14
    # 同期カード
    y += 14
    top = y
    begin_layer(c)
    yy = top + 14
    yy = c.block(inner_x, yy, "同期", 16, DARK, True, inner_w)
    yy = c.block(inner_x, yy + 6,
                 "同期ファイル：cycle-reminder-sync.json",
                 13, MUTED, False, inner_w)
    yy = c.block(inner_x, yy + 2, "最終同期：2027-01-01 09:00",
                 13, MUTED, False, inner_w)
    yy += 4
    yy = c.button(inner_x, yy, inner_w, "同期ファイルを選ぶ")
    yy += 12
    yy = c.button(inner_x, yy, inner_w, "今すぐ同期する")
    yy = c.block(inner_x, yy + 10,
                 "1台目で同期ファイルを作り、2台目では同じファイルを"
                 "選んでください。変更は自動で同期されます。",
                 12, MUTED, False, inner_w)
    yy = c.block(inner_x, yy + 6,
                 "通知は毎日 09:00 に期限のタスクをお知らせします（補助）。"
                 "本命のリマインダーはホーム画面のウィジェットです。",
                 12, MUTED, False, inner_w)
    end_layer(c, top, yy + 14, width_dp)
    y = yy + 14
    # 設定カード（表示テーマ選択）
    y += 14
    top = y
    begin_layer(c)
    yy = top + 14
    yy = c.block(inner_x, yy, "設定", 16, DARK, True, inner_w)
    yy = c.block(inner_x, yy + 8, "表示テーマ", 14, DARK, False, inner_w)
    yy += 8
    # FlatThemeModeSelector: システム全幅、明るい/暗い半分ずつ、高さ48
    for (label, x, w, selected) in [
            ("システムに従う", inner_x, inner_w, True),
            ("明るい", inner_x, (inner_w - 6) / 2, False),
            ("暗い", inner_x + (inner_w - 6) / 2 + 6, (inner_w - 6) / 2, False)]:
        if label == "明るい":
            yy += 48 + 6
        c.d.rounded_rectangle(
            [c.px(x), c.px(yy), c.px(x + w), c.px(yy + 48)],
            radius=22, fill=SECONDARY if selected else CARD,
            outline=ACCENT if selected else BORDER, width=2)
        f = c.font(14, selected)
        tw = c.d.textlength(label, font=f)
        assert tw <= c.px(w) - 16, f"theme option overflow: {label}"
        c.d.text((c.px(x) + (c.px(w) - tw) / 2,
                  c.px(yy) + (c.px(48) - 14 * 2 * c.font_scale) / 2),
                 label, font=f, fill=DARK)
    yy += 48
    yy = c.block(inner_x, yy + 8,
                 "ホーム画面のウィジェットは白地のままです。",
                 12, MUTED, False, inner_w)
    end_layer(c, top, yy + 14, width_dp)
    y = yy + 14
    # 診断カード
    y += 14
    top = y
    begin_layer(c)
    yy = top + 14
    yy = c.block(inner_x, yy, "診断", 16, DARK, True, inner_w)
    yy = c.block(inner_x, yy + 6, "最終送信：まだ送信していません",
                 13, MUTED, False, inner_w)
    yy = c.block(inner_x, yy + 2, "未送信のクラッシュ記録：なし",
                 13, MUTED, False, inner_w)
    yy += 4
    yy = c.button(inner_x, yy, inner_w, "レポートを送信")
    yy = c.block(inner_x, yy + 10,
                 "不具合の調査用に、アプリの状態とログを送信します。"
                 "タスク名や同期ファイルの中身は含まれません。",
                 12, MUTED, False, inner_w)
    end_layer(c, top, yy + 14, width_dp)
    y = yy + 14 + 16
    img = c.img.crop((0, 0, c.w, c.px(y)))
    img.save(out)
    print("wrote", out, img.size)


if __name__ == "__main__":
    render(360, 1.0, "preview/main-360.png")
    render(320, 1.3, "preview/main-320-font13.png")
    render(320, 1.3, "preview/main-dark-320-font13.png", dark=True)
