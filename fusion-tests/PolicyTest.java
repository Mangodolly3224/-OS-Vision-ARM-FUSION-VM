import com.vectras.fusion.FusionPolicy;
public class PolicyTest {
 public static void main(String[] args) {
  if(FusionPolicy.autoMemory(1999)!=1599 || FusionPolicy.autoMemory(-1)!=128 || FusionPolicy.autoMemory(Integer.MAX_VALUE)!=6144) throw new AssertionError();
  if(!FusionPolicy.armAcceleration(2000).endsWith("32") || !FusionPolicy.armAcceleration(7000).endsWith("128")) throw new AssertionError();
  for(String s:new String[]{"-accel tcg", "-machine virt,accel=kvm", "-icount auto"}) if(!FusionPolicy.hasExplicitAcceleration(s)) throw new AssertionError(s);
  if(FusionPolicy.hasExplicitAcceleration("-cpu max")) throw new AssertionError();
 }
}
