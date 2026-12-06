#!/usr/bin/env bash
python3 <<'RECOVERY'
from pathlib import Path
p=Path('app/src/main/java/com/osvision/arm/MainActivity.java');s=p.read_text()
def rep(a,b):
 global s
 assert s.count(a)==1,(a,s.count(a));s=s.replace(a,b)
rep('private boolean immersive;',r'''private boolean immersive;
 private volatile long lastSerial=0;
 private volatile String bootStage="Starting";
 private final java.util.ArrayList<String> detected=new java.util.ArrayList<>();
 private void detectModels(){new Thread(()->{try{Process p=process(engine(),"-cpu","help").start();java.util.ArrayList<String> found=new java.util.ArrayList<>();try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream()))){String l;while((l=r.readLine())!=null){for(String t:l.trim().split("\\s+")){if(t.matches("max(-v[89])?|cortex-a(35|53|55|57|72|76|710)|neoverse-[nv][12]|a64fx")&&!found.contains(t))found.add(t);}}}if(p.waitFor()!=0)return;runOnUiThread(()->{if(running||importing)return;String selected=model.getSelectedItem().toString();java.util.ArrayList<String> list=new java.util.ArrayList<>(java.util.Arrays.asList("cortex-a72","max","cortex-a57"));for(String t:found)if(!list.contains(t))list.add(t);detected.clear();detected.addAll(found);ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,list);a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);model.setAdapter(a);model.setSelection(Math.max(0,list.indexOf(selected)));log("Detected CPU models: "+found);});}catch(Exception e){log("CPU discovery: "+e);}},"cpu-discovery").start();}
 private void recovery(){if(running||importing){log("Stop VM before recovery");return;}String[] names={"Windows: max + GIC3 + SCSI","Windows: max + GIC3 + USB","Windows: Cortex-A76 + GIC3 + SCSI","Baseline: Cortex-A72 + GIC2 + SCSI"};new android.app.AlertDialog.Builder(this).setTitle("Read-only ISO recovery (no system disk)").setItems(names,(d,i)->{String cpu=i==2?"cortex-a76":i==3?"cortex-a72":"max";int n=-1;for(int j=0;j<model.getCount();j++)if(cpu.equals(model.getItemAtPosition(j)))n=j;if(n<0){log("CPU unavailable: "+cpu);return;}model.setSelection(n);gpu.setSelection(0);gic.setSelection(i==3?0:1);controller.setSelection(i==1?1:0);mode.setSelection(0);fw.setSelection(0);tcg.setSelection(0);autoBoot.setChecked(true);cores.setText("1");ram.setText("4096");log("Recovery profile: "+names[i]);start.performClick();}).setNegativeButton("Cancel",null).show();}
 private void watchBoot(Process child){new Thread(()->{String previous="";int same=0;while(vm==child&&child.isAlive()&&!stopRequested){try{Thread.sleep(30000);if(vm!=child||!ready||stopRequested)break;try(LocalSocket q=connect()){BufferedReader in=handshake(q);JSONObject st=command(q,in,"query-status",null);JSONObject stats=command(q,in,"query-blockstats",null);String regs=command(q,in,"human-monitor-command",new JSONObject().put("command-line","info registers")).optString("return");String signature=stats.toString()+regs;boolean active=st.optJSONObject("return")!=null&&st.optJSONObject("return").optBoolean("running");same=active&&signature.equals(previous)?same+1:0;previous=signature;log("Boot stage: "+bootStage+"; serial quiet seconds: "+((android.os.SystemClock.elapsedRealtime()-lastSerial)/1000)+"; "+st);log("Disk I/O: "+stats);if(same>=3)log("Possible stall: repeated register and I/O samples; not proof of a hang. Stop manually before another recovery profile.");}}catch(Exception e){if(vm==child&&!stopRequested)log("Recovery monitor: "+e.getMessage());}}},"boot-watch").start();}
 ''')
rep('setContentView(root);refresh();','setContentView(root);refresh();detectModels();')
rep('small(menus,"Library",()->libraryDialog());','small(menus,"Library",()->libraryDialog());small(menus,"Recovery",()->recovery());')
rep('"-cpu",cm,"-smp"','"-cpu",cm.equals("max")?"max,pauth-impdef=on":cm,"-smp"')
rep('ready=false;prepareRuntime();','ready=false;bootStage="Preparing firmware";lastSerial=android.os.SystemClock.elapsedRealtime();prepareRuntime();')
rep('command(q,in,"cont",null);log("VM state: "+command(q,in,"query-status",null));ready=true;','ready=true;command(q,in,"cont",null);log("VM state: "+command(q,in,"query-status",null));')
rep('screen.connect(socket,vm);if(cb.equals("Boot manager"))','screen.connect(socket,vm);watchBoot(child);if(cb.equals("Boot manager"))')
rep('line.append(ch);if(!confirmed','line.append(ch);if(p==vm){lastSerial=android.os.SystemClock.elapsedRealtime();String t=line.toString();if(t.contains("starting Boot"))bootStage="EFI image start";else if(t.contains("UEFI firmware"))bootStage="Firmware";else if(t.toLowerCase(java.util.Locale.ROOT).contains("press any key to boot"))bootStage="Installer prompt";}if(!confirmed')
# Fix persisted index mapping for discovered models by storing name as well.
rep('e.putBoolean(k+"auto",autoBoot.isChecked())','e.putString(k+"cpuName",model.getSelectedItem().toString());e.putBoolean(k+"auto",autoBoot.isChecked())')
rep('String selected=model.getSelectedItem().toString();','String selected=prefs().getString("vm."+profile+".cpuName",model.getSelectedItem().toString());')
rep('autoBoot.setChecked(prefs().getBoolean(k+"auto",false));','String savedCpu=prefs().getString(k+"cpuName",null);if(savedCpu!=null)for(int j=0;j<model.getCount();j++)if(savedCpu.equals(model.getItemAtPosition(j)))model.setSelection(j);autoBoot.setChecked(prefs().getBoolean(k+"auto",false));')
p.write_text(s)
g=Path('app/build.gradle');g.write_text(g.read_text().replace('versionCode 30','versionCode 31').replace('3.0-alpha','3.1-alpha'))

RECOVERY
