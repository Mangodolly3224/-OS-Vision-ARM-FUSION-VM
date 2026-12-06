#!/usr/bin/env bash
cat > app/src/main/java/com/osvision/arm/MainActivity.java <<'EOF'
package com.osvision.arm;
import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import android.text.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.nio.file.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private TextView status;
    private EditText ram, cores, keyboard;
    private Button select, start, stop;
    private CheckBox bootISO;
    private LinearLayout settings;
    private VncView screen;
    private volatile Process vm;
    private volatile boolean importing, running, stopRequested;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private File iso, disk, firmware, resources, socket;
    private boolean resetText;

    private static final int BG=0xff101820, FG=0xffe6edf3, ACCENT=0xff86d9ce;
    private void log(String msg) {
        runOnUiThread(() -> {
            String s=status.getText()+"\n"+msg;
            status.setText(s.length()>12000?s.substring(s.length()-12000):s);
        });
    }
    private int dp(int n) {return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private Button button(LinearLayout parent,String label,Runnable action) {
        Button b=new Button(this); b.setText(label); b.setAllCaps(false);
        parent.addView(b,new LinearLayout.LayoutParams(-1,-2));
        b.setOnClickListener(v->action.run()); return b;
    }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout r=new LinearLayout(this); r.setOrientation(0); parent.addView(r); return r;
    }
    private Button small(LinearLayout parent,String label,Runnable action) {
        Button b=new Button(this); b.setText(label); b.setAllCaps(false);
        parent.addView(b,new LinearLayout.LayoutParams(0,-2,1)); b.setOnClickListener(v->action.run()); return b;
    }
    private TextView label(LinearLayout p,String s,int size) {
        TextView t=new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(FG); p.addView(t); return t;
    }
    private EditText number(LinearLayout p,String hint,String value) {
        EditText e=new EditText(this); e.setHint(hint); e.setText(value); e.setInputType(2);
        e.setTextColor(FG); e.setHintTextColor(0xffaebbc5);
        p.addView(e,new LinearLayout.LayoutParams(0,-2,1)); return e;
    }
    private void refresh() {runOnUiThread(()->{
        start.setEnabled(!running&&!importing); select.setEnabled(!running&&!importing);
        stop.setEnabled(running);
    });}
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        iso=new File(getFilesDir(),"windows.iso"); disk=new File(getFilesDir(),"windows.img");
        firmware=new File(getFilesDir(),"uefi-11.fd"); resources=new File(getFilesDir(),"qemu-data-11");
        socket=new File(getCacheDir(),"vm.sock");
        LinearLayout root=new LinearLayout(this); root.setOrientation(1); root.setBackgroundColor(BG);
        root.setPadding(dp(10),dp(6),dp(10),dp(6));
        root.setOnApplyWindowInsetsListener((v,i)->{
            if(Build.VERSION.SDK_INT>=30){android.graphics.Insets in=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(in.left+dp(10),in.top+dp(6),in.right+dp(10),in.bottom+dp(6));}
            return i;
        });
        label(root,"OS Vision ARM 1.1",24).setTextColor(ACCENT);
        LinearLayout bar=row(root);
        small(bar,"Settings",()->settings.setVisibility(settings.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        stop=small(bar,"Stop VM",()->{stopRequested=true;Process p=vm;if(p!=null)p.destroy();log("Stop requested");});
        ScrollView settingsScroll=new ScrollView(this); settings=new LinearLayout(this);settings.setOrientation(1);settingsScroll.addView(settings);
        root.addView(settingsScroll,new LinearLayout.LayoutParams(-1,dp(212)));
        label(settings,"Memory (MB) / virtual CPUs",13);
        LinearLayout numbers=row(settings);ram=number(numbers,"RAM MB","4096");cores=number(numbers,"CPUs","4");
        bootISO=new CheckBox(this);bootISO.setTextColor(FG);bootISO.setText("Attach installer ISO");bootISO.setChecked(true);settings.addView(bootISO);
        select=button(settings,"Select or replace ARM64 ISO",()->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,100);
        });
        start=button(settings,"Start virtual machine",()->{
            if(running||importing)return;
            String m=ram.getText().toString(),c=cores.getText().toString();boolean attach=bootISO.isChecked();
            running=true;stopRequested=false;refresh();settings.setVisibility(View.GONE);settingsScroll.getLayoutParams().height=dp(1);settingsScroll.requestLayout();
            worker.execute(()->launch(m,c,attach));
        });
        bar.getChildAt(0).setOnClickListener(v->{boolean show=settings.getVisibility()!=View.VISIBLE;settings.setVisibility(show?View.VISIBLE:View.GONE);settingsScroll.getLayoutParams().height=show?dp(212):dp(1);settingsScroll.requestLayout();});
        button(settings,"Test native QEMU engine",()->new Thread(()->{
            try {Process p=process(engine(),"--version").start();readOutput(p);}catch(Exception e){log(e.toString());}
        }).start());
        screen=new VncView(this,this::log);root.addView(screen,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout keys=row(root);
        small(keys,"Esc",()->screen.tapKey(0xff1b));small(keys,"Tab",()->screen.tapKey(0xff09));
        small(keys,"Enter",()->screen.tapKey(0xff0d));small(keys,"Backspace",()->screen.tapKey(0xff08));
        LinearLayout mouse=row(root);
        small(mouse,"Left click",()->{screen.setButton(1);log("Touch: left button");});
        small(mouse,"Right click",()->{screen.setButton(4);log("Touch: right button");});
        small(mouse,"Ctrl+Alt+Del",()->screen.combo(new int[]{0xffe3,0xffe9,0xffff}));
        keyboard=new EditText(this);keyboard.setSingleLine();keyboard.setTextColor(FG);keyboard.setHintTextColor(0xffaebbc5);
        keyboard.setHint("Tap here to type into Windows");keyboard.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        keyboard.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);root.addView(keyboard,new LinearLayout.LayoutParams(-1,-2));
        keyboard.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int count,int after){} public void onTextChanged(CharSequence s,int st,int before,int count){} public void afterTextChanged(Editable e){
            if(resetText||e.length()==0)return;String text=e.toString();resetText=true;e.clear();resetText=false;
            text.codePoints().forEach(cp->screen.tapKey(cp<=255?cp:0x01000000|cp));
        }});
        keyboard.setOnEditorActionListener((v,id,event)->{screen.tapKey(0xff0d);return true;});
        ScrollView logs=new ScrollView(this);status=new TextView(this);status.setTextSize(11);status.setTextColor(FG);logs.addView(status);
        root.addView(logs,new LinearLayout.LayoutParams(-1,dp(88)));status.setText(iso.exists()?"ISO available. Select Start VM.":"Import your Windows ARM64 ISO first.");
        setContentView(root);refresh();
    }
    private String engine(){return getApplicationInfo().nativeLibraryDir+"/libqemuengine.so";}
    private ProcessBuilder process(String... args){ProcessBuilder p=new ProcessBuilder(args);p.environment().put("LD_LIBRARY_PATH",getApplicationInfo().nativeLibraryDir);p.environment().put("HOME",getFilesDir().getAbsolutePath());p.environment().put("TMPDIR",getCacheDir().getAbsolutePath());p.redirectErrorStream(true);return p;}
    private void copy(InputStream in,File f)throws IOException{try(InputStream src=in;OutputStream out=new FileOutputStream(f)){byte[] buf=new byte[1024*1024];int n;while((n=src.read(buf))!=-1)out.write(buf,0,n);}}
    @Override protected void onActivityResult(int r,int s,Intent data){super.onActivityResult(r,s,data);
        if(r!=100||s!=RESULT_OK||data==null||importing||running)return;
        importing=true;refresh();log("Importing ISO; do not start VM yet.");
        worker.execute(()->{File temp=new File(getFilesDir(),"windows.iso.part");try{
            copy(getContentResolver().openInputStream(data.getData()),temp);
            if(temp.length()<32768)throw new IOException("ISO is too small");
            Files.move(temp.toPath(),iso.toPath(),StandardCopyOption.REPLACE_EXISTING);
            log("ISO imported: "+iso.length()+" bytes");
        }catch(Exception e){temp.delete();log("Import failed: "+e);}finally{importing=false;refresh();}});
    }
    private void prepareRuntime()throws IOException{
        if(!resources.isDirectory()&&!resources.mkdirs())throw new IOException("Cannot create runtime directory");
        if(!new File(resources,".complete").exists()){
            try(ZipInputStream z=new ZipInputStream(getAssets().open("qemu-data.zip"))){ZipEntry entry;byte[] buf=new byte[65536];while((entry=z.getNextEntry())!=null){
                File out=new File(resources,entry.getName());if(!out.getCanonicalPath().startsWith(resources.getCanonicalPath()+File.separator))throw new IOException("Unsafe resource path");
                if(entry.isDirectory()){out.mkdirs();continue;}out.getParentFile().mkdirs();try(OutputStream f=new FileOutputStream(out)){int n;while((n=z.read(buf))!=-1)f.write(buf,0,n);}z.closeEntry();
            }}
            if(!new File(resources,"keymaps/en-us").isFile())throw new IOException("Missing en-us keymap");
            new File(resources,".complete").createNewFile();
        }
        if(!firmware.isFile())copy(getAssets().open("uefi.fd"),firmware);
    }
    private void readOutput(Process p)throws Exception{try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream()))){String s;while((s=r.readLine())!=null)log(s);}log("Process exit code: "+p.waitFor());}
    private void launch(String m,String c,boolean attach){
        try{
            int memory=Integer.parseInt(m),cpu=Integer.parseInt(c);if(memory<1024||memory>8192||cpu<1||cpu>8)throw new IOException("RAM 1024-8192; CPUs 1-8");
            if(attach&&!iso.isFile())throw new IOException("Import ISO first");
            prepareRuntime();if(stopRequested)return;
            if(!disk.exists()){if(!attach)throw new IOException("No installed disk; attach an ISO first");try(RandomAccessFile f=new RandomAccessFile(disk,"rw")){f.setLength(64L*1024*1024*1024);}}
            socket.delete();
            ArrayList<String> a=new ArrayList<>(Arrays.asList(engine(),"-L",resources.getAbsolutePath(),"-k","en-us",
                "-machine","virt","-accel","tcg","-cpu","max","-smp",String.valueOf(cpu),"-m",String.valueOf(memory),"-bios",firmware.getAbsolutePath(),
                "-drive","if=none,id=os,format=raw,file="+disk,"-device","nvme,drive=os,serial=OSVISION,bootindex=2",
                "-device","qemu-xhci","-device","usb-kbd","-device","usb-tablet","-device","ramfb",
                "-display","none","-vnc","unix:"+socket.getAbsolutePath(),"-nic","none","-serial","none","-monitor","none"));
            if(attach){a.addAll(Arrays.asList("-drive","if=none,id=cd,media=cdrom,readonly=on,file="+iso,"-device","usb-storage,drive=cd,bootindex=1"));}
            vm=process(a.toArray(new String[0])).start();if(stopRequested){vm.destroy();return;}
            log("QEMU process launched; connecting private VNC display...");screen.connect(socket,vm);
            readOutput(vm);
        }catch(Exception e){log("VM error: "+e);}finally{screen.disconnect();Process p=vm;if(p!=null&&p.isAlive())p.destroy();vm=null;socket.delete();running=false;refresh();}
    }
    @Override protected void onDestroy(){stopRequested=true;Process p=vm;if(p!=null)p.destroy();screen.dispose();worker.shutdown();super.onDestroy();}
}
EOF
