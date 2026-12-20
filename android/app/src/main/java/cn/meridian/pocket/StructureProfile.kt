package cn.meridian.pocket

// Edge i joins vertex i to i + 1. A missing portal is not a zero-height portal.
internal object StructureProfile {
    private val tag = Regex("""(?:^|\s)(tunnel|bridge|roadplan:structure_grade|roadplan:portal_grade_unknown)=(\S+)""")
    data class Edge(val kind:String?,val slope:Double?,val unknown:Boolean)
    fun edge(tags: String?):Edge? {
        if (tags.isNullOrBlank() || tags.contains("route=ferry") || tags.contains("direct_segment")) return null
        var kind:String?=null
        var slope:Double?=null
        var unknown=false
        if (tags.contains("tunnel=") || tags.contains("bridge=") || tags.contains("roadplan:")) {
            for(m in tag.findAll(tags)) {
                val value=m.groupValues[2]
                when(m.groupValues[1]) {
                    "tunnel" -> if(value!="no" && value!="culvert") kind="tunnel"
                    "bridge" -> if(value!="no" && kind==null) kind="bridge"
                    "roadplan:structure_grade" -> slope=value.toDoubleOrNull()?.takeIf { it.isFinite() }
                    "roadplan:portal_grade_unknown" -> unknown=value=="1"
                }
            }
        }
        return Edge(kind,slope,unknown)
    }

    fun correct(raw: List<Place>, edges: List<Edge?>): List<Place> {
        require(raw.size==edges.size+1)
        val points=raw.toMutableList()
        var start=0
        while (start<edges.size) {
            val e=edges[start]
            if(e?.kind==null) { start++; continue }
            var end=start+1
            while(end<edges.size && edges[end]?.kind==e.kind && edges[end]?.slope==e.slope) end++
            val hasIn=edges.getOrNull(start-1)!=null
            val hasOut=edges.getOrNull(end)!=null
            val a=points[start].height
            val b=points[end].height
            val length=(start until end).sumOf { raw[it].distance(raw[it+1]) }
            val slope=if(hasIn && hasOut && a!=null && b!=null && length>0) (b-a)/length else e.slope
            val base=when {
                slope==null -> null
                !hasIn && hasOut && b!=null -> b-slope*length
                else -> a ?: b?.minus(slope*length)
            }
            var distance=0.0
            for (i in start..end) {
                if(i>start) distance+=raw[i-1].distance(raw[i])
                if(i==start && hasIn && a!=null || i==end && hasOut && b!=null) continue
                points[i]=raw[i].copy(height=if(base!=null && slope!=null) base+slope*distance else null)
            }
            start=end
        }
        return points
    }
}
