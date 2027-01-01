#!/usr/bin/env bash
# make_scene.sh <in.mp4> <out.mp4> <cx> <cy>  — crop to the panel (1392x2160), half speed, seamless loop.
# The output's last frames dissolve into its first ones, so it ends exactly where it starts.
set -euo pipefail
IN="$1"; OUT="$2"; CX="$3"; CY="$4"; SPEED=0.5
read W H FPS <<< $(ffprobe -v error -select_streams v:0 -show_entries stream=width,height,r_frame_rate -of csv=p=0 "$IN" | head -1 | tr ',' ' ')
DUR=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$IN")
eval $(python3 - "$W" "$H" "$FPS" "$DUR" "$CX" "$CY" "$SPEED" <<'PY'
import sys
from fractions import Fraction
W,H=int(sys.argv[1]),int(sys.argv[2]); fps=float(Fraction(sys.argv[3])); d=float(sys.argv[4])-0.15
cx,cy,sp=map(float,sys.argv[5:8]); A=1392/2160
h=min(H,W/A); w=h*A
x=max(0,min(W-w,cx*W-w/2)); y=max(0,min(H-h,cy*H-h/2))
e=lambda v:int(v)//2*2
s=1.0 if d>=11 else 0.0
l=min(40,(d-s)/sp); f=min(2.5,l/4)
rt='fps=30' if fps*sp>=29.5 else 'minterpolate=fps=30:mi_mode=blend'
print(f"CROP={e(w)}:{e(h)}:{e(x)}:{e(y)} SKIP={s:.3f} L={l:.3f} F={f:.3f} INLEN={l*sp+0.2:.3f} SHIFT={l-2*f:.3f} RETIME={rt}")
PY
)
echo "$W x $H @ $FPS, ${DUR}s -> crop $CROP, ${L}s loop ($RETIME)"
ffmpeg -nostdin -hide_banner -loglevel error -y -ss "$SKIP" -t "$INLEN" -i "$IN" -filter_complex "\
[0:v]crop=$CROP,scale=1392:2160:flags=lanczos,setsar=1,setpts=PTS/$SPEED,$RETIME,format=yuv420p,trim=duration=$L,setpts=PTS-STARTPTS,split[a][b];\
[a]trim=start=$F,setpts=PTS-STARTPTS[main];\
[b]trim=end=$F,setpts=PTS-STARTPTS,format=yuva420p,fade=t=in:st=0:d=$F:alpha=1,setpts=PTS+$SHIFT/TB[head];\
[main][head]overlay=shortest=1:format=auto,format=yuv420p[v]" \
  -map "[v]" -an -r 30 -c:v libx264 -preset fast -crf 18 -maxrate 16M -bufsize 32M \
  -profile:v high -level:v 5.1 -pix_fmt yuv420p -g 60 -keyint_min 60 -movflags +faststart "$OUT"
ffprobe -v error -show_entries format=duration,size -of csv=p=0 "$OUT"
