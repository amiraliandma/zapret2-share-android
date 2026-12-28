#!/system/bin/sh
# Stops nfqws2 and removes the iptables rules. Run as root.
D=/data/local/tmp/zapret2

if [ -f "$D/nfqws2.pid" ]; then
  PID=$(cat "$D/nfqws2.pid" 2>/dev/null)
  if [ -n "$PID" ]; then
    kill "$PID" 2>/dev/null
    sleep 1
    kill -9 "$PID" 2>/dev/null
  fi
  rm -f "$D/nfqws2.pid"
fi
killall nfqws2 2>/dev/null

for C in ZAPRET2_POST ZAPRET2_PRE; do
  iptables -t mangle -F $C 2>/dev/null
done
iptables -t mangle -D POSTROUTING -j ZAPRET2_POST 2>/dev/null
iptables -t mangle -D PREROUTING -j ZAPRET2_PRE 2>/dev/null
iptables -t mangle -X ZAPRET2_POST 2>/dev/null
iptables -t mangle -X ZAPRET2_PRE 2>/dev/null
echo OK
