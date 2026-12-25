package com.zimujun.app.pipeline

import com.zimujun.app.model.ServiceEvent
import com.zimujun.app.model.ServiceState

/**
 * 纯 Kotlin 服务状态机，不依赖 Android Framework，便于全量 JVM 单元测试。
 *
 * 关键强约束：任何活跃态（[ServiceState.LOADING_MODELS]、[ServiceState.RUNNING_CAPTURE]、
 * [ServiceState.PAUSED]）收到 [ServiceEvent.ProjectionStopped] 或 [ServiceEvent.StopRequested]
 * 时，均必须无条件进入 [ServiceState.STOPPING] 并经 [ServiceEvent.CleanupComplete] 回收至 [ServiceState.IDLE]。
 */
class ServiceStateMachine(initial: ServiceState = ServiceState.IDLE) {
    @Volatile
    var state: ServiceState = initial
        private set

    @Synchronized
    fun transition(event: ServiceEvent): ServiceState {
        val next = when (state) {
            ServiceState.IDLE -> when (event) {
                ServiceEvent.StartRequested -> ServiceState.CHECKING_MODELS
                else -> ServiceState.IDLE
            }

            ServiceState.CHECKING_MODELS -> when (event) {
                ServiceEvent.ModelsValid -> ServiceState.REQUESTING_PERMISSION
                is ServiceEvent.ModelsInvalid -> ServiceState.IDLE
                ServiceEvent.StopRequested,
                ServiceEvent.ProjectionStopped -> ServiceState.IDLE
                else -> state
            }

            ServiceState.REQUESTING_PERMISSION -> when (event) {
                ServiceEvent.PermissionGranted -> ServiceState.LOADING_MODELS
                ServiceEvent.PermissionDenied -> ServiceState.IDLE
                ServiceEvent.StopRequested,
                ServiceEvent.ProjectionStopped -> ServiceState.IDLE
                else -> state
            }

            ServiceState.LOADING_MODELS -> when (event) {
                ServiceEvent.ModelsLoaded -> ServiceState.RUNNING_CAPTURE
                is ServiceEvent.ModelsLoadFailed -> ServiceState.STOPPING
                ServiceEvent.StopRequested,
                ServiceEvent.ProjectionStopped -> ServiceState.STOPPING
                else -> state
            }

            ServiceState.RUNNING_CAPTURE -> when (event) {
                ServiceEvent.PauseRequested -> ServiceState.PAUSED
                ServiceEvent.StopRequested,
                ServiceEvent.ProjectionStopped -> ServiceState.STOPPING
                else -> state
            }

            ServiceState.PAUSED -> when (event) {
                ServiceEvent.ResumeRequested -> ServiceState.RUNNING_CAPTURE
                ServiceEvent.StopRequested,
                ServiceEvent.ProjectionStopped -> ServiceState.STOPPING
                else -> state
            }

            ServiceState.STOPPING -> when (event) {
                ServiceEvent.CleanupComplete -> ServiceState.IDLE
                else -> ServiceState.STOPPING
            }
        }
        state = next
        return next
    }
}
