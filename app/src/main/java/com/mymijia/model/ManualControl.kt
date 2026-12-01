package com.mymijia.model

import miwu.miot.model.miot.MiotScene

/**
 * A "手动控制" (manual control / manual scene) created in the Mi Home app.
 */
data class ManualControl(
    val homeId: Long,
    val ownerUid: Long,
    val scene: MiotScene,
) {
    val name: String get() = scene.name
    val key: String get() = scene.sceneId
}
