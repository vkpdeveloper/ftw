package com.vkpdeveloper.ftw.link

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentAppActionsTest {
    @Test
    fun actionIdIsReadFromActionIdNotTheRequestNumber() {
        // As it arrives: the computer's request number travels as id.
        val m = JSONObject().put("t", "agent.act").put("id", 42).put("action", "app_action").put("pkg", "com.google.android.apps.maps").put("action_id", "r.find_place")
        assertEquals("r.find_place", AgentAppActions.actionId(m))
    }

    @Test
    fun aBatchStepFromAnOlderComputerStillCarriesItAsId() {
        assertEquals("s.set_alarm", AgentAppActions.actionId(JSONObject().put("action", "app_action").put("id", " s.set_alarm ")))
    }

    @Test
    fun theRequestNumberAloneIsNoActionId() {
        assertEquals("", AgentAppActions.actionId(JSONObject().put("action", "app_action").put("id", 7)))
    }
}
