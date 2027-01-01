# 周期リマインダー R8 keep ルール（v1.9 で minify 有効化）
#
# 確認した範囲では追加の keep は不要:
# - Application / MainActivity / 各 Receiver（ウィジェット・
#   アラーム・起動）はマニフェストから参照されるため R8 が保持する。
# - リフレクション（Class.forName 等）でクラス名を組み立てる箇所、
#   Gson/Moshi 等のシリアライズ、enum の valueOf 依存はない
#   （状態判定は int 定数 STATUS_*、保存に enum 名を使っていない）。
# - 保存（filesDir/data.json）と同期ファイルの JSON は org.json
#   （Android フレームワーク）で、キー文字列で読み書きするだけ
#   なので難読化の影響を受けない。保存形式も従来どおり。
# - SAF（Storage Access Framework）の Intent、アラーム・通知の
#   PendingIntent はクラス名の文字列に依存しない（明示 Intent）。
# - Glance の ActionCallback は使っていない（タップは
#   actionStartActivity のみ）ため、コールバッククラスの keep も不要。
#
# 診断レポートのクラッシュ記録（例外クラスとフレーム）が読めるよう、
# ソースファイル名と行番号だけは残す。
-keepattributes SourceFile,LineNumberTable
