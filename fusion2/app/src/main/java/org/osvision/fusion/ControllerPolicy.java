package org.osvision.fusion;
public final class ControllerPolicy {
 private ControllerPolicy(){}
 public static int axis(float value,int previous,float deadzone){
  if(!Float.isFinite(value)) return 0;
  float enter=Math.max(0.25f,Math.min(0.85f,deadzone));
  float exit=enter*0.65f;
  if(previous==1 && value>exit)return 1;
  if(previous==-1 && value< -exit)return -1;
  return value>=enter?1:value<=-enter?-1:0;
 }
 public static String button(int code){
  switch(code){
   case 96:return "space"; case 97:return "esc"; case 99:return "e"; case 100:return "r";
   case 102:return "q"; case 103:return "f"; case 104:return "shift"; case 105:return "ctrl";
   case 108:return "ret"; case 109:return "tab"; case 106:return "c"; case 107:return "v";
   case 19:return "up"; case 20:return "down"; case 21:return "left"; case 22:return "right";
   default:return null;
  }
 }
}
