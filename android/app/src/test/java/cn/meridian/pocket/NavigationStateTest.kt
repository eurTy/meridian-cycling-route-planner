package cn.meridian.pocket

import org.junit.Test
import org.junit.Assert.*

class NavigationStateTest {
    @Test fun fourUniqueTabDestinations() {
        assertEquals(listOf("主页","地图","记录","设置"),AppTab.entries.map { it.label })
        assertEquals(setOf(AppTab.MAP),AppTab.entries.filter { it.showsMap }.toSet())
    }
    @Test fun onlyLeavingMapCommitsAnEditAndDismissesTheTrackPreview() {
        for(a in AppTab.entries)for(b in AppTab.entries)for(edit in listOf(true,false)){
            val state=tabTransition(a,b,edit)
            assertEquals(b,state.to)
            assertEquals(a==AppTab.MAP && b!=a && edit,state.endEdit)
            assertEquals(a==AppTab.MAP && b!=a,state.dismissPreview)
        }
    }
    @Test fun noticeDoesNotShowProtocolDetails(){
        assertEquals("已导入 3 条骑行",publicNotice("已导入 3 条骑行"))
        assertFalse(publicNotice("HTTP failed 500 token").contains("token"))
    }
}
