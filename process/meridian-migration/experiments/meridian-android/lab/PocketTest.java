import java.io.*;
import java.util.*;
import java.nio.file.*;
import btools.router.*;

public class PocketTest {
  static OsmNodeNamed stop(String ll, String name) {
    var xy=ll.split(",");
    var n=new OsmNodeNamed();
    n.ilon=(int)Math.round((180+Double.parseDouble(xy[0]))*1e6);
    n.ilat=(int)Math.round((90+Double.parseDouble(xy[1]))*1e6);
    n.name=name;
    return n;
  }
  public static void main(String[] args) throws Exception {
    Locale.setDefault(Locale.ROOT);
    var data = Path.of("../brouter-core").toAbsolutePath().normalize();
    for(String line:Files.readAllLines(Path.of("lab/points.txt"))){
      if(line.isBlank()) continue;
      String[] fields=line.split(" ");
      for (String profile: List.of("main-road","distance","climb","frontage-first")){
        var pts = new ArrayList<OsmNodeNamed>();
        for(int j=1;j<fields.length;j++) pts.add(stop(fields[j],j==1?"from":j==fields.length-1?"to":"via"+j));
        var rc = new RoutingContext();
        rc.localFunction=data.resolve("profiles2/cycling-"+(profile.equals("climb")?"distance":profile)+".brf").toString();
        rc.keyValues = new HashMap<>();
        if(profile.equals("distance")||profile.equals("climb"))rc.keyValues.put("roadplan_strategy",profile.equals("climb")?"2":"0");
        long t=System.nanoTime();
        var e = new RoutingEngine(null,null,data.resolve("segments4").toFile(),pts,rc);
        e.quite=true;
        e.doRun(30000);
        long ms=(System.nanoTime()-t)/1000000L;
        var r=e.getFoundTrack();
        String id=fields[0]+"-"+profile;
        if(r==null||r.nodes.size()<2||e.getErrorMessage()!=null){System.out.println(id+" fail "+e.getErrorMessage()); continue;}
        try(var w=Files.newBufferedWriter(Path.of("lab",id+".json"))){
          w.write("[");
          int i=0, miss=0;
          for(var n:r.nodes) {
            if(i++>0) w.write(",");
            String elevation=n.getSElev()==Short.MIN_VALUE?"null":Double.toString(n.getSElev()/4.);
            if(elevation.equals("null"))miss++;
            w.write("["+(n.getILon()-180000000)/1e6+","+(n.getILat()-90000000)/1e6+","+elevation+"]");
          }
          w.write("]");
          System.out.printf("%s %dm %dpt %dms missing=%d%n",id,r.distance,r.nodes.size(),ms,miss);
        }
      }
    }
  }
}
