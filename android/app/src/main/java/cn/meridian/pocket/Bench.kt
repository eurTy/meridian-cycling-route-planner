package cn.meridian.pocket

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.roundToInt

object Bench {
    private fun javaBytes() = Runtime.getRuntime().run { totalMemory()-freeMemory() }
    private fun nativeBytes() = Debug.getNativeHeapAllocatedSize()
    private fun sample(s:String) {
        Log.i(TAG,"lab $s javaBytes=${javaBytes()} nativeBytes=${nativeBytes()} pssKiB=${Debug.getPss()}")
    }
    private fun settle() {
        System.gc()
        Thread.sleep(700)
    }
    fun measure(engine:Engine,id:Long) {
        Log.i(TAG,"lab begin api=${android.os.Build.VERSION.SDK_INT} arch=${android.os.Build.SUPPORTED_ABIS.joinToString()} intervalMs=15")
        settle(); sample("initial")
        fun batch(label:String,n:Int, action:(Int)->Track) {
            val sampling=AtomicBoolean(true)
            var jMax=javaBytes()
            var nMax=nativeBytes()
            val sampler=thread(name="heap-sampler",isDaemon=true) {
                while(sampling.get()) {
                    jMax=maxOf(jMax,javaBytes())
                    nMax=maxOf(nMax,nativeBytes())
                    Thread.sleep(15)
                }
            }
            try {
                repeat(n) { i ->
                    engine.guard(id)
                    val t=SystemClock.elapsedRealtimeNanos()
                    val track=action(i)
                    val ms=(SystemClock.elapsedRealtimeNanos()-t)/1e6
                    Log.i(TAG,"lab $label #${i+1} ms=$ms m=${track.meters.roundToInt()} up=${track.ascent} down=${track.descent} pts=${track.nodes.size} missing=${track.nodes.count{it.height==null}}")
                }
            } finally {
                sampling.set(false)
                sampler.join()
            }
            Log.i(TAG,"lab $label peakJavaBytes=$jMax peakNativeBytes=$nMax")
            sample("$label end")
            settle(); sample("$label settled")
        }
        batch("short",3) { engine.route(id,Strategy.MAIN) }
        batch("long",3) { engine.route(id,Strategy.MAIN,points=Demo.longRide) }
        sample("edits baseline")
        batch("edits",20) { i ->
            val f=(i%10 - 5)*.00008
            val p=if(i%2==0) Place(115.8647+f,28.696) else Place(115.883+f,28.680)
            engine.route(id,Strategy.MAIN,p)
        }
        Thread.sleep(2000); sample("final")
        Log.i(TAG,"lab complete")
    }
}
