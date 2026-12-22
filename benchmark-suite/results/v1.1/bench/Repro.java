import dev.starbeam.engine.*;
import java.util.*;
public class Repro {
  static void run(SealEngine e,String name,List<SealEngine.EngineChange> cs){try{var r=e.applyChanges(cs);System.out.println(name+" OK toggles="+r.actualToggles+" A="+e.aCount()+" groups="+e.groupIds());}catch(Throwable t){System.out.println(name+" FAIL: "+t);t.printStackTrace();}}
  public static void main(String[] a){
    BinaryStarMap m=new BinaryStarMap(224,320,224); m.resetAllPassable(); SealEngine e=new SealEngine(m); e.rebuildIndexFromMap();
    int cx=108,cy=164,cz=108;
    List<SealEngine.EngineChange> cs=new ArrayList<>();
    for(int x=cx-4;x<=cx+4;x++)for(int y=cy-4;y<=cy+4;y++)for(int z=cz-4;z<=cz+4;z++)cs.add(SealEngine.EngineChange.passable(x,y,z));
    int[][] b={{2,0,0},{-2,0,0},{0,2,0},{0,-2,0},{0,0,2},{0,0,-2}}; for(int[] d:b)cs.add(SealEngine.EngineChange.barrier(cx+d[0],cy+d[1],cz+d[2])); run(e,"s1",cs);
    cs=new ArrayList<>(); for(int x=cx-8;x<=cx+8;x++)for(int y=cy-8;y<=cy+8;y++)for(int z=cz-8;z<=cz+8;z++)cs.add(SealEngine.EngineChange.passable(x,y,z)); run(e,"clear8",cs);
  }
}