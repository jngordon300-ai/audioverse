#!/usr/bin/env python3
"""Optional local-only AudioVerse Watch Pro service. Python standard library + FFmpeg."""
import argparse, contextlib, hmac, json, math, os, re, secrets, shutil, subprocess, tempfile, threading, time, webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse, parse_qs
TOKEN=secrets.token_urlsafe(32)
ROOT=Path(__file__).resolve().parent
HTML=ROOT/'AudioVerse-v0.20.4-File-Explorer.html'  # keep the AudioVerse HTML beside this file under this name
CAP=4*1024**3
DEMUX='mov,matroska,webm,avi,mpeg,mpegts,flv,asf,ogg,mp3,wav,flac,aac'
FORMATS={
 'mp4':['-c:v','libx264','-preset','fast','-crf','22','-pix_fmt','yuv420p','-c:a','aac','-b:a','192k','-movflags','+faststart'],
 'mkv':['-c:v','libx264','-preset','fast','-crf','22','-pix_fmt','yuv420p','-c:a','aac','-b:a','192k'],
 'webm':['-c:v','libvpx-vp9','-deadline','good','-cpu-used','4','-crf','32','-b:v','0','-c:a','libopus','-b:a','128k'],
 'mp3':['-vn','-c:a','libmp3lame','-q:a','2'],
 'm4a':['-vn','-c:a','aac','-b:a','192k','-movflags','+faststart'],
 'wav':['-vn','-c:a','pcm_s16le'],
 'flac':['-vn','-c:a','flac'],
}
VIDEO={'mp4','mkv','webm'}
JOBS={};LOCK=threading.Lock(); TMP=None; FFMPEG=None
def options(q):
    def get(k,d): return q.get(k,[d])[0]
    fmt=get('format','mp4'); res=get('resolution','source'); rot=get('rotate','0'); mute=get('mute','0')
    start=float(get('start','0'));end=float(get('end','0'))
    if fmt not in FORMATS or res not in ('source','1080','720','480') or rot not in ('0','90','180','270') or mute not in ('0','1'): raise ValueError('Invalid export options')
    if not all(math.isfinite(x) and 0<=x<=86400 for x in (start,end)) or (end and end<=start): raise ValueError('Invalid trim time')
    if fmt not in VIDEO and mute=='1': raise ValueError('Cannot remove audio from an audio-only export')
    name=re.sub(r'[^A-Za-z0-9._-]+','_',Path(get('name','video')).stem)[:70].strip('._') or 'video'
    return dict(fmt=fmt,res=res,rot=rot,mute=mute,start=start,end=end,name=f'{name}-AudioVerse.{fmt}')
def command(inp,out,o):
    cmd=[FFMPEG,'-nostdin','-hide_banner','-loglevel','error','-y','-protocol_whitelist','file,pipe','-format_whitelist',DEMUX,'-ss',str(o['start']),'-i',str(inp)]
    if o['end']:cmd+=['-t',str(o['end']-o['start'])]
    if o['fmt'] in VIDEO:
        cmd+=['-map','0:v:0','-map','0:a:0?','-sn','-dn','-map_metadata','-1','-map_chapters','-1']
        filters={'0':[],'90':['transpose=1'],'180':['hflip','vflip'],'270':['transpose=2']}[o['rot']][:]
        if o['res']!='source':filters+=["scale=-2:'min(ih,%s)'"%o['res']]
        filters+=['scale=trunc(iw/2)*2:trunc(ih/2)*2']
        cmd+=['-vf',','.join(filters)]
        if o['mute']=='1':cmd+=['-an']
    else:cmd+=['-map','0:a:0','-sn','-dn','-map_metadata','-1','-map_chapters','-1']
    return cmd+FORMATS[o['fmt']]+['-fs',str(CAP),'-progress','pipe:1','-nostats',str(out)]
def run(j,o):
    out=j['dir']/o['name'];inp=j['dir']/'source.bin'
    try:
        with open(j['dir']/'stderr.log','wb') as err:
            with LOCK:
                if j.get('cancel'):j['status']='cancelled';return
                p=subprocess.Popen(command(inp,out,o),stdout=subprocess.PIPE,stderr=err,text=True);j['process']=p
            for line in p.stdout:
                if line.startswith('out_time_us='):
                    try:j['progress']=round(int(line.split('=',1)[1])/1e6,1)
                    except ValueError:pass
            rc=p.wait()
        if j.get('cancel'):j['status']='cancelled'
        elif rc or not out.exists() or not out.stat().st_size or out.stat().st_size>=CAP-1024*1024:
            j['error']=(j['dir']/'stderr.log').read_text(errors='replace')[-1200:] or 'Output empty, failed, or exceeded size limit.';j['status']='error'
        else:j['output']=out;j['status']='done'
    except Exception as e:j['error']=str(e);j['status']='error'
    finally:
        j.pop('process',None)
        with contextlib.suppress(OSError):inp.unlink()
        if j['status']!='done':
            with contextlib.suppress(OSError):out.unlink()
class Handler(BaseHTTPRequestHandler):
    server_version='AudioVerseLocal/1'
    def log_message(self,*_):pass
    def check_host(self):return self.headers.get('Host')==f'127.0.0.1:{self.server.server_port}'
    def auth(self,query=None):
        tok=self.headers.get('X-AudioVerse-Token','')
        if query is not None:tok=query.get('token',[''])[0]
        origin=self.headers.get('Origin')
        return self.check_host() and (not origin or origin==f'http://127.0.0.1:{self.server.server_port}') and hmac.compare_digest(tok,TOKEN)
    def respond(self,status,data):
        b=json.dumps(data).encode();self.send_response(status);self.send_header('Content-Type','application/json');self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(b)));self.end_headers();self.wfile.write(b)
    def get_job(self,q):return JOBS.get(q.get('id',[''])[0])
    def do_GET(self):
        u=urlparse(self.path);q=parse_qs(u.query)
        if not self.check_host():return self.respond(403,{'error':'Invalid host'})
        if u.path=='/':
            b=HTML.read_bytes().replace(b'<meta name="av-local-token" content="">',f'<meta name="av-local-token" content="{TOKEN}">'.encode(),1)
            self.send_response(200);self.send_header('Content-Type','text/html; charset=utf-8');self.send_header('Cache-Control','no-store');self.send_header('Referrer-Policy','no-referrer');self.send_header('X-Frame-Options','DENY');self.send_header('Content-Security-Policy',"frame-ancestors 'none'");self.send_header('X-Content-Type-Options','nosniff');self.send_header('Content-Length',str(len(b)));self.end_headers();self.wfile.write(b);return
        if u.path=='/av-api/status' and self.auth():
            j=self.get_job(q)
            if not j:return self.respond(404,{'error':'Unknown job'})
            return self.respond(200,{k:j.get(k) for k in ('status','error','name','progress')})
        if u.path=='/av-api/download' and self.auth(q if 'token' in q else None):
            j=self.get_job(q)
            if not j or j['status']!='done':return self.respond(404,{'error':'Output unavailable'})
            f=j['output'];name=j['name'];self.send_response(200);self.send_header('Content-Type','application/octet-stream');self.send_header('Content-Disposition',f'attachment; filename="{name}"');self.send_header('X-AudioVerse-Name',name);self.send_header('Content-Length',str(f.stat().st_size));self.send_header('Cache-Control','no-store');self.send_header('Referrer-Policy','no-referrer');self.end_headers()
            with f.open('rb') as r:shutil.copyfileobj(r,self.wfile,1024*1024)
            return
        self.respond(403,{'error':'Not authorized'})
    def do_POST(self):
        u=urlparse(self.path);q=parse_qs(u.query)
        if not self.auth():return self.respond(403,{'error':'Not authorized'})
        if u.path=='/av-api/cancel':
            j=self.get_job(q)
            if not j:return self.respond(404,{'error':'Unknown job'})
            with LOCK:
                if j['status'] in ('upload','running'):
                    j['cancel']=True
                    if j.get('process'):j['process'].terminate()
            return self.respond(200,{'status':j['status']})
        if u.path!='/av-api/convert':return self.respond(404,{'error':'Unknown endpoint'})
        try:
            o=options(q);n=int(self.headers.get('Content-Length','0'))
            if self.headers.get('Content-Type')!='application/octet-stream' or not 0<n<=CAP:raise ValueError('Choose a file up to 4 GiB')
            if shutil.disk_usage(TMP).free<n+CAP:raise ValueError('Insufficient local scratch space (source size plus 4 GiB required)')
        except (ValueError,OverflowError) as e:return self.respond(400,{'error':str(e)})
        with LOCK:
            if any(j['status'] in ('upload','running') for j in JOBS.values()):return self.respond(409,{'error':'Only one active conversion at a time'})
            # Keep only the two latest finished jobs to limit scratch disk use.
            while len(JOBS)>=2:
                key=next(iter(JOBS));old=JOBS.pop(key);shutil.rmtree(old['dir'],ignore_errors=True)
            key=secrets.token_hex(16);d=Path(TMP)/key;d.mkdir();j={'status':'upload','dir':d,'name':o['name'],'progress':0};JOBS[key]=j
        try:
            self.connection.settimeout(120)
            with (d/'source.bin').open('wb') as f:
                left=n
                while left:
                    b=self.rfile.read(min(left,1024*1024))
                    if not b:raise ValueError('Incomplete upload')
                    f.write(b);left-=len(b)
            j['status']='running';threading.Thread(target=run,args=(j,o),daemon=True).start();return self.respond(202,{'id':key})
        except Exception as e:
            j['status']='error';j['error']=str(e);shutil.rmtree(d,ignore_errors=True);return self.respond(400,{'error':'Upload failed'})
def main():
    global TMP,FFMPEG
    p=argparse.ArgumentParser();p.add_argument('--port',type=int,default=0);p.add_argument('--no-open',action='store_true');p.add_argument('--scratch',help='Optional local scratch directory with ample free space');a=p.parse_args()
    FFMPEG=shutil.which('ffmpeg')
    if not FFMPEG:raise SystemExit('FFmpeg not found. On macOS: brew install ffmpeg')
    if not HTML.is_file():raise SystemExit('Keep the Watch Pro HTML beside this launcher.')
    with tempfile.TemporaryDirectory(prefix='audioverse-',dir=a.scratch) as TMP:
        server=ThreadingHTTPServer(('127.0.0.1',a.port),Handler);url=f'http://127.0.0.1:{server.server_port}/'
        print('AudioVerse Watch Pro: '+url,flush=True);print('Local conversion scratch only; download outputs before stopping. Ctrl-C to stop.',flush=True)
        if not a.no_open:webbrowser.open(url)
        try:server.serve_forever()
        except KeyboardInterrupt:pass
        finally:
            server.server_close()
            for j in JOBS.values():
                if j.get('process'):j['process'].terminate()
if __name__=='__main__':main()
