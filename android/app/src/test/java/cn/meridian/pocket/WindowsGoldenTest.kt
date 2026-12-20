package cn.meridian.pocket

import com.google.gson.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class WindowsGoldenTest(private val group:String,private val name:String,private val sample:JsonObject){
    companion object{
        @JvmStatic @Parameterized.Parameters(name="{0} / {1}") fun cases():List<Array<Any>>{
            val root=JsonParser.parseString(File("../golden/windows-v1.1.0.json").readText()).asJsonObject
            return listOf("structures","strategies","bends").flatMap{group->root.getAsJsonArray(group).map{
                arrayOf<Any>(group,it.asJsonObject["id"].asString,it.asJsonObject)
            }}.also{require(it.size==20)}
        }
    }
    private fun points(key:String)=sample.getAsJsonArray(key).map { item->
        val a=item.asJsonArray
        Place(a[0].asDouble,a[1].asDouble,if(a.size()>2&&!a[2].isJsonNull)a[2].asDouble else null)
    }
    @Test fun compare(){
        when(group){
            "structures"->{
                val edges=sample.getAsJsonArray("edgeTags").map{StructureProfile.edge(it.asString)}
                val track=Track(StructureProfile.correct(points("points"),edges))
                val expected=sample["expected"].asJsonObject
                assertEquals(expected["ascentM"].asInt,track.ascent)
                assertEquals(expected["descentM"].asInt,track.descent)
                expected.getAsJsonArray("z").forEachIndexed { i,z->
                    if(z.isJsonNull)assertNull(track.nodes[i].height)
                    else assertEquals(z.asDouble,track.nodes[i].height!!,1e-6)
                }
            }
            "strategies"->{
                val gson=Gson()
                val base=gson.fromJson(sample["base"],Metric::class.java)
                val list=sample.getAsJsonArray("candidates").map{gson.fromJson(it,Metric::class.java)}
                val mode=when(sample["mode"].asString){
                    "cycle-main" -> Strategy.MAIN
                    "cycle-low-climb" -> Strategy.CLIMB
                    "cycle-shortest" ->Strategy.SHORT
                    else -> error(name)
                }
                assertEquals(sample["expectedIndex"].asInt,chooseStrategy(mode,base,list))
            }
            "bends"->assertEquals(sample.getAsJsonArray("expectedRemoved").map{it.asInt},retracedBends(points("line"),points("via")))
            else->fail(name)
        }
    }
}
