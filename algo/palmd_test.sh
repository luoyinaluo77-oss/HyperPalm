#!/system/bin/sh
# 限时运行 palmd 并同步录制原始输入、判定日志与虚拟设备输出。
# 用法：su -c "sh /data/local/tmp/palmd_test.sh <秒数> [标签]"
SECS=${1:-180}
TAG=${2:-palmd}
LOG=/data/local/tmp/${TAG}.log
IN=/data/local/tmp/${TAG}_in.txt
OUT=/data/local/tmp/${TAG}_out.txt
NODE=/data/local/tmp/${TAG}_evnode
rm -f "$LOG" "$IN" "$OUT" "$NODE"
chmod 755 /data/local/tmp/palmd-arm64
timeout "$SECS" /data/local/tmp/palmd-arm64 -v -r "$IN" > "$LOG" 2>&1 &
PID=$!
sleep 1
EV=$(grep -A6 "palmd-filtered-touch" /proc/bus/input/devices | grep -o "event[0-9]*" | head -1)
echo "$EV" > "$NODE"
if [ -n "$EV" ]; then
  timeout $((SECS - 2)) /data/local/tmp/evrec -d /dev/input/$EV -s $((SECS - 2)) > "$OUT" 2>&1 &
fi
echo "started pid=$PID ev=$EV secs=$SECS tag=$TAG"
