#!/system/bin/sh
# Starts zapret2 (nfqws2) + iptables NFQUEUE rules. Run as root.
D=/data/local/tmp/zapret2
cd "$D" || exit 1

sh "$D/stop.sh" >/dev/null 2>&1
rm -f "$D/nfqws2.pid" "$D/nfqws2.log"

M="-m mark ! --mark 0x40000000/0x40000000"
Q="-j NFQUEUE --queue-num 200 --queue-bypass"
CB="--connbytes-mode=packets --connbytes 1:15"

iptables -t mangle -N ZAPRET2_POST 2>/dev/null
iptables -t mangle -F ZAPRET2_POST
iptables -t mangle -C POSTROUTING -j ZAPRET2_POST 2>/dev/null || iptables -t mangle -A POSTROUTING -j ZAPRET2_POST
iptables -t mangle -N ZAPRET2_PRE 2>/dev/null
iptables -t mangle -F ZAPRET2_PRE
iptables -t mangle -C PREROUTING -j ZAPRET2_PRE 2>/dev/null || iptables -t mangle -A PREROUTING -j ZAPRET2_PRE

# outgoing (locally generated)
iptables -t mangle -A ZAPRET2_POST $M -p udp --dport 443 -m connbytes --connbytes-dir=original $CB $Q 2>/dev/null || iptables -t mangle -A ZAPRET2_POST $M -p udp --dport 443 $Q
iptables -t mangle -A ZAPRET2_POST $M -p tcp -m multiport --dports 80,443 -m connbytes --connbytes-dir=original $CB $Q 2>/dev/null || iptables -t mangle -A ZAPRET2_POST $M -p tcp -m multiport --dports 80,443 $Q
iptables -t mangle -A ZAPRET2_POST $M -p tcp -m multiport --dports 80,443 --tcp-flags fin fin $Q
iptables -t mangle -A ZAPRET2_POST $M -p tcp -m multiport --dports 80,443 --tcp-flags rst rst $Q

# incoming (replies)
iptables -t mangle -A ZAPRET2_PRE -p udp --sport 443 -m connbytes --connbytes-dir=reply $CB $Q 2>/dev/null || iptables -t mangle -A ZAPRET2_PRE -p udp --sport 443 $Q
iptables -t mangle -A ZAPRET2_PRE -p tcp -m multiport --sports 80,443 -m connbytes --connbytes-dir=reply $CB $Q 2>/dev/null || iptables -t mangle -A ZAPRET2_PRE -p tcp -m multiport --sports 80,443 $Q
iptables -t mangle -A ZAPRET2_PRE -p tcp -m multiport --sports 80,443 --tcp-flags syn,ack syn,ack $Q
iptables -t mangle -A ZAPRET2_PRE -p tcp -m multiport --sports 80,443 --tcp-flags fin fin $Q
iptables -t mangle -A ZAPRET2_PRE -p tcp -m multiport --sports 80,443 --tcp-flags rst rst $Q

# arguments: one per line
set --
while IFS= read -r line; do
  case "$line" in
    ""|"#"*) continue ;;
  esac
  set -- "$@" "$line"
done < "$D/nfqws2.args"

./nfqws2 "$@" &
PID=$!
echo "$PID" > "$D/nfqws2.pid"

sleep 2
if kill -0 "$PID" 2>/dev/null; then
  echo "OK $PID"
  exit 0
fi
echo "FAIL"
cat "$D/nfqws2.log" 2>/dev/null
sh "$D/stop.sh" >/dev/null 2>&1
exit 1
