#!/usr/bin/env bash
python3 <<'PY'
from pathlib import Path
p=Path('app/src/main/java/com/osvision/arm/MainActivity.java');s=p.read_text()
def rep(a,b):
 global s
 assert s.count(a)==1,(a,s.count(a));s=s.replace(a,b)
rep('private boolean resetText;', '''private boolean resetText;
 private CheckBox autoBoot, qmpKeys;
 private volatile boolean autoConfirm, useQmpKeys;
 private boolean immersive;
 private final java.util.HashMap<Integer,Integer> heldKeys=new java.util.HashMap<>();
 private final ExecutorService keyWorker=Executors.newSingleThreadExecutor();
 private void keyTap(int sym,String qcode){if(!running)return;if(useQmpKeys&&ready)sendQmpKey(qcode);else screen.tapKey(sym);}
 private void sendQmpKey(String key){if(!ready)return;keyWorker.execute(()->{try(LocalSocket q=connect()){command(q,handshake(q),"human-monitor-command",new JSONObject().put("command-line","sendkey "+key+" 150"));}catch(Exception e){log("QMP key: "+e.getMessage());}});}
 private void autoPress(Process child){new Thread(()->{try{for(int i=0;i<90&&ready&&vm==child&&!stopRequested;i++){Thread.sleep(1000);if(!ready||vm!=child||stopRequested)break;sendQmpKey("ret");}}catch(InterruptedException e){Thread.currentThread().interrupt();}},"boot-confirm").start();}
 private void fullscreen(){immersive=!immersive;setRequestedOrientation(immersive?android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);getWindow().getDecorView().setSystemUiVisibility(immersive?5894:0);}
 private int symbol(KeyEvent e){int k=e.getKeyCode();switch(k){case 19:return 0xff52;case 20:return 0xff54;case 21:return 0xff51;case 22:return 0xff53;case 66:case 160:return 0xff0d;case 61:return 0xff09;case 111:return 0xff1b;case 67:return 0xff08;case 112:return 0xffff;case 59:return 0xffe1;case 60:return 0xffe2;case 113:return 0xffe3;case 114:return 0xffe4;case 57:return 0xffe9;case 58:return 0xffea;case 117:return 0xffeb;case 118:return 0xffec;case 122:return 0xff50;case 123:return 0xff57;case 92:return 0xff55;case 93:return 0xff56;case 124:return 0xff63;default:if(k>=131&&k<=142)return 0xffbe+k-131;if(k>=29&&k<=54)return 'a'+k-29;int u=e.getUnicodeChar(0);return u>0&&u<0x110000?(u<=255?u:0x01000000|u):0;}}
 @Override public boolean dispatchKeyEvent(KeyEvent e){if(!running||screen==null||e.getDeviceId()<0||!e.isFromSource(android.view.InputDevice.SOURCE_KEYBOARD))return super.dispatchKeyEvent(e);int k=e.getKeyCode();if(k==KeyEvent.KEYCODE_BACK||k==KeyEvent.KEYCODE_VOLUME_UP||k==KeyEvent.KEYCODE_VOLUME_DOWN||k==KeyEvent.KEYCODE_POWER)return super.dispatchKeyEvent(e);int id=e.getDeviceId()*1024+k;if(e.getAction()==KeyEvent.ACTION_DOWN){int sym=symbol(e);if(sym==0)return super.dispatchKeyEvent(e);heldKeys.put(id,sym);screen.physicalKey(sym,true);return true;}if(e.getAction()==KeyEvent.ACTION_UP){Integer sym=heldKeys.remove(id);if(sym!=null){screen.physicalKey(sym,false);return true;}}return super.dispatchKeyEvent(e);}
 ''')
rep('button(settings,"Reset UEFI settings"', '''autoBoot=new CheckBox(this);autoBoot.setText("Auto Enter for first 90 seconds (installer only)");autoBoot.setTextColor(FG);settings.addView(autoBoot);
 qmpKeys=new CheckBox(this);qmpKeys.setText("Use QMP for navigation buttons");qmpKeys.setTextColor(FG);qmpKeys.setChecked(true);settings.addView(qmpKeys);
 button(settings,"Reset UEFI settings"''')
rep('running=true;stopRequested=false;','autoConfirm=autoBoot.isChecked();useQmpKeys=qmpKeys.isChecked();running=true;stopRequested=false;')
rep('LinearLayout mouse=row(root);','LinearLayout nav=row(root);small(nav,"Up",()->keyTap(0xff52,"up"));small(nav,"Down",()->keyTap(0xff54,"down"));small(nav,"Left",()->keyTap(0xff51,"left"));small(nav,"Right",()->keyTap(0xff53,"right"));small(nav,"Fullscreen",()->fullscreen());LinearLayout mouse=row(root);')
for sym,key in [('ff1b','esc'),('ff09','tab'),('ff0d','ret'),('ff08','backspace')]:
 s=s.replace('()->screen.tapKey(0x'+sym+')','()->keyTap(0x'+sym+',"'+key+'")')
rep('screen.connect(socket,vm);if(cb.equals("Boot manager"))','screen.connect(socket,vm);if(attach&&autoConfirm&&!cb.equals("Boot manager"))autoPress(child);if(cb.equals("Boot manager"))')
rep('monitor.shutdownNow();','monitor.shutdownNow();keyWorker.shutdownNow();')
s=s.replace('"CPUs","4"','"CPUs","1"').replace('"CPU", "max","cortex-a72","cortex-a57"','"CPU", "cortex-a72","max","cortex-a57"').replace('"GIC","3","2"','"GIC","2","3"')
p.write_text(s)
p=Path('app/src/main/java/com/osvision/arm/VncView.java');s=p.read_text()
rep('public void tapKey(int sym)', '''public void physicalKey(int sym,boolean down){Session s=current;if(s==null||s.closed)return;input.execute(()->{try{sendKey(s,sym,down);}catch(IOException e){s.close();}});}
 @Override public boolean onGenericMotionEvent(MotionEvent e){if(!e.isFromSource(InputDevice.SOURCE_MOUSE))return super.onGenericMotionEvent(e);return mouseEvent(e);}
 private boolean mouseEvent(MotionEvent e){Session s=current;if(s==null||s.closed||s.w==0||s.h==0)return false;RectF d=destination(s.w,s.h);if(d.width()<=0||d.height()<=0)return false;int x=Math.max(0,Math.min(s.w-1,(int)((e.getX()-d.left)*s.w/d.width()))),y=Math.max(0,Math.min(s.h-1,(int)((e.getY()-d.top)*s.h/d.height())));int b=e.getButtonState();int mask=((b&1)!=0?1:0)|((b&2)!=0?4:0)|((b&4)!=0?2:0);int wheel=e.getActionMasked()==MotionEvent.ACTION_SCROLL?(e.getAxisValue(MotionEvent.AXIS_VSCROLL)>0?8:e.getAxisValue(MotionEvent.AXIS_VSCROLL)<0?16:0):0;input.execute(()->{try{s.send(packet(5,mask|wheel,x,y,0,0));if(wheel!=0)s.send(packet(5,mask,x,y,0,0));}catch(IOException ex){s.close();}});return true;}
 public void tapKey(int sym)''')
rep('public boolean onTouchEvent(MotionEvent e){','public boolean onTouchEvent(MotionEvent e){if(e.isFromSource(InputDevice.SOURCE_MOUSE))return mouseEvent(e);')
p.write_text(s)

PY
