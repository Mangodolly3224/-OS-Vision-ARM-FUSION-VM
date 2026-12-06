import org.osvision.fusion.ControllerPolicy;
public class ControllerPolicyTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){
  check(ControllerPolicy.axis(0,0,.35f)==0);
  check(ControllerPolicy.axis(.8f,0,.35f)==1);
  check(ControllerPolicy.axis(-.8f,0,.35f)==-1);
  check(ControllerPolicy.axis(.3f,1,.35f)==1);
  check(ControllerPolicy.axis(-.3f,-1,.35f)==-1);
  check(ControllerPolicy.axis(.1f,1,.35f)==0);
  check(ControllerPolicy.axis(-.1f,-1,.35f)==0);
  check(ControllerPolicy.axis(Float.NaN,1,.35f)==0);
  check(ControllerPolicy.axis(Float.POSITIVE_INFINITY,0,.35f)==0);
  check(ControllerPolicy.axis(-1,1,.35f)==-1);
  int[] codes={96,97,99,100,102,103,104,105,108,109,106,107,19,20,21,22};
  String[] keys={"space","esc","e","r","q","f","shift","ctrl","ret","tab","c","v","up","down","left","right"};
  for(int i=0;i<codes.length;i++)check(keys[i].equals(ControllerPolicy.button(codes[i])));
  check(ControllerPolicy.button(-1)==null);
  System.out.println("Controller policy tests passed");
 }
}