package com.zimujun.app.pipeline

import com.zimujun.app.model.ServiceEvent
import com.zimujun.app.model.ServiceState
import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceStateMachineTest {

    @Test
    fun normalHappyPath() {
        val sm = ServiceStateMachine()
        assertEquals(ServiceState.IDLE, sm.state)
        assertEquals(ServiceState.CHECKING_MODELS, sm.transition(ServiceEvent.StartRequested))
        assertEquals(ServiceState.REQUESTING_PERMISSION, sm.transition(ServiceEvent.ModelsValid))
        assertEquals(ServiceState.LOADING_MODELS, sm.transition(ServiceEvent.PermissionGranted))
        assertEquals(ServiceState.RUNNING_CAPTURE, sm.transition(ServiceEvent.ModelsLoaded))
        assertEquals(ServiceState.PAUSED, sm.transition(ServiceEvent.PauseRequested))
        assertEquals(ServiceState.RUNNING_CAPTURE, sm.transition(ServiceEvent.ResumeRequested))
        assertEquals(ServiceState.STOPPING, sm.transition(ServiceEvent.StopRequested))
        assertEquals(ServiceState.IDLE, sm.transition(ServiceEvent.CleanupComplete))
    }

    @Test
    fun projectionStoppedFromLoadingModelsForcesStopping() {
        val sm = ServiceStateMachine(ServiceState.LOADING_MODELS)
        assertEquals(ServiceState.STOPPING, sm.transition(ServiceEvent.ProjectionStopped))
        // 清理完成前不应被 ModelsLoaded 拉回运行态
        assertEquals(ServiceState.STOPPING, sm.transition(ServiceEvent.ModelsLoaded))
        assertEquals(ServiceState.IDLE, sm.transition(ServiceEvent.CleanupComplete))
    }

    @Test
    fun projectionStoppedFromPausedForcesStopping() {
        val sm = ServiceStateMachine(ServiceState.PAUSED)
        assertEquals(ServiceState.STOPPING, sm.transition(ServiceEvent.ProjectionStopped))
        assertEquals(ServiceState.IDLE, sm.transition(ServiceEvent.CleanupComplete))
    }

    @Test
    fun modelsInvalidReturnsIdle() {
        val sm = ServiceStateMachine(ServiceState.CHECKING_MODELS)
        assertEquals(
            ServiceState.IDLE,
            sm.transition(ServiceEvent.ModelsInvalid(listOf("silero_vad.onnx"))),
        )
    }

    @Test
    fun duplicateStopOrInvalidEventIsSafeNoOp() {
        val sm = ServiceStateMachine(ServiceState.IDLE)
        assertEquals(ServiceState.IDLE, sm.transition(ServiceEvent.ProjectionStopped))
        assertEquals(ServiceState.IDLE, sm.transition(ServiceEvent.StopRequested))
        assertEquals(ServiceState.IDLE, sm.transition(ServiceEvent.CleanupComplete))
    }
}
