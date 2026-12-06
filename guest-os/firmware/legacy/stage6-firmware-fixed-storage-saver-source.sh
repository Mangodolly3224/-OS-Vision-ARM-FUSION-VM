#!/usr/bin/env bash
python3 <<'PY'
from pathlib import Path
p=Path('app/src/main/java/com/osvision/arm/MainActivity.java')
s=p.read_text()
def rep(a,b):
 global s
 assert s.count(a)==1, (a,s.count(a))
 s=s.replace(a,b)
rep('import android.os.*;', 'import android.os.*;\nimport java.lang.Process;\nimport android.net.LocalSocket;\nimport android.net.LocalSocketAddress;\nimport org.json.JSONObject;')
rep('private boolean resetText;', """private boolean resetText;
 private Spinner model,gpu,gic,controller,mode,fw,tcg;
 private ScrollView logScroll;
 private File qmp,code,vars,qcow; private volatile boolean ready;
 private android.net.Uri uri;
 private final ExecutorService monitor=Executors.newSingleThreadExecutor();
 """)
rep('socket=new File(getCacheDir(),"vm.sock");', """socket=new File(getCacheDir(),"vm.sock");
 qmp=new File(getCacheDir(),"qmp.sock");
 code=new File(getFilesDir(),"uefi-code-v20.fd"); vars=new File(getFilesDir(),"uefi-vars-v20.fd");
 qcow=new File(getFilesDir(),"windows.qcow2");
 String saved=getPreferences(0).getString("iso_uri",null); if(saved!=null)uri=android.net.Uri.parse(saved);
 """)
rep('OS Vision ARM 1.1','OS Vision ARM 2.3')
rep('status.setText(s.length()>12000?s.substring(s.length()-12000):s);','status.setText(s.length()>16000?s.substring(s.length()-16000):s); if(logScroll!=null)logScroll.post(()->logScroll.fullScroll(View.FOCUS_DOWN));')
rep('ScrollView logs=new ScrollView(this);','ScrollView logs=new ScrollView(this);logScroll=logs;')
rep('bootISO=new CheckBox(this);bootISO.setTextColor(FG);bootISO.setText("Attach installer ISO");bootISO.setChecked(true);settings.addView(bootISO);', """model=choice("CPU", "max","cortex-a72","cortex-a57");
 gpu=choice("Graphics","ramfb","virtio-gpu-pci"); gic=choice("GIC","3","2");
 controller=choice("ISO controller","SCSI","USB");
 fw=choice("Firmware","Legacy BIOS","Persistent PFLASH");tcg=choice("TCG threads","single","multi");
 mode=choice("Boot mode","ISO only","Install QCOW2","Boot QCOW2","Install raw","Boot raw","UEFI only","Boot manager","Minimal firmware","Framebuffer test");
 button(settings,"Reset UEFI settings",()->{if(!running&&!importing){if(!vars.exists()||vars.delete())log("UEFI settings reset");else log("Reset failed");}});
 button(settings,"Validate ISO",()->{if(!running&&!importing)worker.execute(()->{try(ParcelFileDescriptor fd=openIso()){log(inspect(fd));}catch(Exception e){log(e.toString());}});});
 button(settings,"Storage and RAM",()->{ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();((ActivityManager)getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);log("Free storage MB: "+getFilesDir().getUsableSpace()/1048576+"; available RAM MB: "+mi.availMem/1048576);});
 button(settings,"Copy logs",()->((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("OS Vision",status.getText())));
 """)
rep('Select or replace ARM64 ISO','Select ISO directly (no copy)')
rep('i.addCategory(Intent.CATEGORY_OPENABLE);','i.addCategory(Intent.CATEGORY_OPENABLE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);')
rep('boolean attach=bootISO.isChecked();','String cm=model.getSelectedItem().toString(), cg=gpu.getSelectedItem().toString(), ci=gic.getSelectedItem().toString(), cs=controller.getSelectedItem().toString(), cb=mode.getSelectedItem().toString(), cf=fw.getSelectedItem().toString(), ct=tcg.getSelectedItem().toString();')
rep('launch(m,c,attach)','launch(m,c,cm,cg,ci,cs,cb,cf,ct)')
rep('LinearLayout mouse=row(root);','LinearLayout diag=row(root);small(diag,"VM status",()->query("query-status"));small(diag,"ISO",()->query("query-block"));small(diag,"Boot menu",()->bootMenu());LinearLayout debug=row(root);small(debug,"CPU registers",()->hmp("info registers"));small(debug,"Frame info",()->hmp("info vnc"));LinearLayout mouse=row(root);')
rep('status.setText(iso.exists()?"ISO available. Select Start VM.":"Import your Windows ARM64 ISO first.");','status.setText(uri!=null||iso.exists()?"ISO available":"Select ISO directly");')
a=s.index('              private void prepareRuntime()') if '              private void prepareRuntime()' in s else s.index('private void prepareRuntime()')
b=s.index('@Override protected void onActivityResult')
s=s[:b]+r"""private Spinner choice(String title,String... values){label(settings,title,13);Spinner v=new Spinner(this);ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,values);a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);v.setAdapter(a);settings.addView(v);return v;}
 private ParcelFileDescriptor openIso()throws Exception{ParcelFileDescriptor fd=uri==null?ParcelFileDescriptor.open(iso,ParcelFileDescriptor.MODE_READ_ONLY):getContentResolver().openFileDescriptor(uri,"r");if(fd==null)throw new IOException("Cannot open ISO");try{android.system.Os.lseek(fd.getFileDescriptor(),0,0);return fd;}catch(Exception e){fd.close();throw e;}}
 @Override protected void onActivityResult(int r,int result,Intent data){super.onActivityResult(r,result,data);if(r!=100||result!=RESULT_OK||data==null||running)return;try{android.net.Uri u=data.getData();getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);uri=u;getPreferences(0).edit().putString("iso_uri",u.toString()).apply();log("ISO selected; no copy made");}catch(Exception e){log(e.toString());}}
 private String inspect(ParcelFileDescriptor fd)throws Exception{return IsoProbe.inspect(fd);}
 private void bootMenu(){if(!ready){log("VM monitor not ready");return;}monitor.execute(()->{try(LocalSocket q=connect()){BufferedReader in=handshake(q);command(q,in,"system_reset",null);for(int i=0;i<12&&ready;i++){command(q,in,"human-monitor-command",new JSONObject().put("command-line","sendkey esc"));Thread.sleep(400);}log("Boot menu requested; use display keyboard to navigate");}catch(Exception e){log(e.toString());}});}
 private JSONObject command(LocalSocket sock,BufferedReader in,String name,JSONObject args)throws Exception{JSONObject j=new JSONObject();j.put("execute",name);if(args!=null)j.put("arguments",args);sock.getOutputStream().write((j.toString()+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));sock.getOutputStream().flush();String line;while((line=in.readLine())!=null){JSONObject r=new JSONObject(line);if(r.has("error"))throw new IOException(r.toString());if(r.has("return"))return r;}throw new IOException("QMP closed");}
 private LocalSocket connect()throws Exception{for(int i=0;i<100&&!stopRequested;i++){LocalSocket q=new LocalSocket();try{q.connect(new LocalSocketAddress(qmp.getAbsolutePath(),LocalSocketAddress.Namespace.FILESYSTEM));q.setSoTimeout(10000);return q;}catch(IOException e){q.close();Thread.sleep(100);}}throw new IOException("QMP unavailable");}
 private BufferedReader handshake(LocalSocket q)throws Exception{BufferedReader in=new BufferedReader(new InputStreamReader(q.getInputStream()));if(in.readLine()==null)throw new IOException("No QMP greeting");command(q,in,"qmp_capabilities",null);return in;}
 private void hmp(String cmd){if(!ready){log("VM monitor not ready");return;}monitor.execute(()->{try(LocalSocket q=connect()){log(command(q,handshake(q),"human-monitor-command",new JSONObject().put("command-line",cmd)).optString("return"));}catch(Exception e){log(e.toString());}});}
 private void query(String name){if(!ready){log("VM monitor not ready");return;}monitor.execute(()->{try(LocalSocket q=connect()){log(command(q,handshake(q),name,null).toString());}catch(Exception e){log(e.toString());}});}
 """+s[a:]
rep('if(!firmware.isFile())copy(getAssets().open("uefi.fd"),firmware);','if(!firmware.isFile())copy(getAssets().open("uefi.fd"),firmware);if(!code.isFile())copy(getAssets().open("uefi-code.fd"),code);if(!vars.isFile())copy(getAssets().open("uefi-vars.fd"),vars);')
a=s.index('private void launch(');b=s.index('@Override protected void onDestroy()',a)
s=s[:a]+r"""private void launch(String m,String c,String cm,String cg,String ci,String cs,String cb,String cf,String ct){
 try{int memory=Integer.parseInt(m),cpu=Integer.parseInt(c);if(memory<1024||memory>8192||cpu<1||cpu>8)throw new IOException("Invalid RAM/CPU");
 boolean minimal=cb.equals("Minimal firmware"), frame=cb.equals("Framebuffer test");boolean attach=cb.equals("ISO only")||cb.equals("Boot manager")||cb.startsWith("Install"), useDisk=!minimal&&!frame&&!cb.equals("ISO only")&&!cb.equals("UEFI only")&&!cb.equals("Boot manager"), dynamic=cb.endsWith("QCOW2");
 ready=false;prepareRuntime();if(stopRequested)return;socket.delete();qmp.delete();
 ArrayList<String> a=new ArrayList<>(Arrays.asList(engine(),"-L",resources.getAbsolutePath(),"-k","en-us","-machine","virt,gic-version="+ci,"-accel","tcg,thread="+ct+",tb-size="+(memory<=2048?32:64),"-cpu",cm,"-smp",c,"-m",m,"-device",frame?"ramfb":cg,"-display","none","-vnc","unix:"+socket,"-qmp","unix:"+qmp+",server=on,wait=off","-nic","none","-serial","stdio","-monitor","none","-boot","menu=on","-S"));
 if(frame){File test=new File(getFilesDir(),"frame-test.bin");if(!test.isFile())copy(getAssets().open("frame-test.bin"),test);a.addAll(Arrays.asList("-kernel",test.getAbsolutePath()));}else if(cf.equals("Legacy BIOS"))a.addAll(Arrays.asList("-bios",firmware.getAbsolutePath()));else a.addAll(Arrays.asList("-drive","if=pflash,unit=0,format=raw,readonly=on,file="+code,"-drive","if=pflash,unit=1,format=raw,file="+vars));
 if(!minimal&&!frame)a.addAll(Arrays.asList("-device","qemu-xhci,id=usb","-device","usb-kbd","-device","usb-tablet"));log("Firmware: "+cf+"; TCG: "+ct+"; mode: "+cb);
 if(useDisk){File d=dynamic?qcow:disk;if(!d.exists()){if(!attach)throw new IOException("No disk");if(dynamic)QcowCreator.create(d);else try(RandomAccessFile f=new RandomAccessFile(d,"rw")){f.setLength(64L<<30);}}a.addAll(Arrays.asList("-drive","if=none,id=os,format="+(dynamic?"qcow2":"raw")+",file="+d,"-device","nvme,drive=os,serial=OSVISION,bootindex=2"));}
 if(attach&&cs.equals("SCSI"))a.addAll(Arrays.asList("-device","virtio-scsi-pci,id=scsi"));
 try(ParcelFileDescriptor fd=attach?openIso():null){if(fd!=null)log(inspect(fd));vm=process(a.toArray(new String[0])).start();Process child=vm;Thread output=new Thread(()->{try{readOutput(child);}catch(Exception e){log(e.toString());}});output.start();
 try(LocalSocket q=connect()){BufferedReader in=handshake(q);if(fd!=null){q.setFileDescriptorsForSend(new FileDescriptor[]{fd.getFileDescriptor()});JSONObject set=command(q,in,"add-fd",null).getJSONObject("return");q.setFileDescriptorsForSend(null);JSONObject file=new JSONObject().put("driver","file").put("filename","/dev/fdset/"+set.getInt("fdset-id"));JSONObject node=new JSONObject().put("driver","raw").put("node-name","installer").put("read-only",true).put("file",file);command(q,in,"blockdev-add",node);JSONObject dev=new JSONObject().put("driver",cs.equals("SCSI")?"scsi-cd":"usb-storage").put("drive","installer").put("bootindex",1);if(cs.equals("SCSI"))dev.put("bus","scsi.0");command(q,in,"device_add",dev);JSONObject blocks=command(q,in,"query-block",null);log("ISO attached; block devices: "+blocks.getJSONArray("return").length()+"; fdset: "+set.getInt("fdset-id"));}command(q,in,"cont",null);log("VM state: "+command(q,in,"query-status",null));ready=true;}
 screen.connect(socket,vm);if(cb.equals("Boot manager"))bootMenu();child.waitFor();output.join();}
 }catch(Exception e){log("VM error: "+e);}finally{ready=false;screen.disconnect();Process p=vm;if(p!=null&&p.isAlive())p.destroy();vm=null;socket.delete();qmp.delete();running=false;refresh();}}
 """+s[b:]
rep('worker.shutdown();','worker.shutdown();monitor.shutdownNow();')
s=s.replace('status.setTextSize(11);','status.setTextSize(12);status.setTypeface(android.graphics.Typeface.MONOSPACE);status.setTextIsSelectable(true);status.setPadding(12,8,12,8);status.setBackgroundColor(0xff101827);')
s=s.replace('label(root,"OS Vision ARM 2.3",24).setTextColor(ACCENT);','label(root,"OS VISION  /  2.3",24).setTextColor(0xff53d9c5);label(root,"FIRMWARE RECOVERY  •  ARM64",12).setTextColor(0xffa3b8cc);')
p.write_text(s)
g=Path('app/build.gradle');g.write_text(g.read_text().replace('com.osvision.arm.v11','com.osvision.arm.v12').replace('versionCode 2','versionCode 24').replace('1.1-alpha','2.3-alpha'))
g=Path('app/src/main/AndroidManifest.xml');g.write_text(g.read_text().replace('OS Vision ARM 1.1','OS Vision ARM 2.3'))
PY
cat > app/src/main/java/com/osvision/arm/QcowCreator.java <<'EOF'
package com.osvision.arm;
import java.io.*;
public final class QcowCreator {
 public static void create(File d)throws IOException {
 File t=new File(d.getPath()+".part"); int c=65536;
 try(RandomAccessFile f=new RandomAccessFile(t,"rw")){f.setLength(0);f.setLength(4L*c);f.writeInt(0x514649fb);f.writeInt(2);f.writeLong(0);f.writeInt(0);f.writeInt(16);f.writeLong(64L<<30);f.writeInt(0);f.writeInt(128);f.writeLong(3L*c);f.writeLong(c);f.writeInt(1);f.writeInt(0);f.writeLong(0);f.seek(c);f.writeLong(2L*c);f.seek(2L*c);for(int i=0;i<4;i++)f.writeShort(1);f.getFD().sync();}catch(IOException e){t.delete();throw e;}if(!t.renameTo(d))throw new IOException("Cannot create disk");
 }
}
EOF
