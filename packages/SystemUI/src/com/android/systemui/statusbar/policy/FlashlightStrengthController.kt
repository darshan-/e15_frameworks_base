/*
 * Copyright (C) 2025 AxionOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */
package com.android.systemui.statusbar.policy

import android.annotation.WorkerThread
import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log
import com.android.systemui.Prefs
import com.android.systemui.dagger.SysUISingleton
import javax.inject.Inject
import java.util.concurrent.Executor

@SysUISingleton
class FlashlightStrengthController @Inject constructor(
    private val ctx: Context,
    private val executor: Executor
) {
    private val cm: CameraManager =
        ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var torchId: String? = null

    private val _torchOn
        get() = Settings.Secure.getInt(
            ctx.contentResolver,
            Settings.Secure.FLASHLIGHT_ENABLED, 0) != 0

    var torchOn: Boolean
        get() = _torchOn
        set(value) {
            if (value == torchOn) return
            executor.execute {
                torchId?.let { id ->
                    runCatching {
                        cm.setTorchMode(id, value)
                        logger("Torch mode changed: torchOn=$value")
                    }.onFailure {
                        logger("Failed to set torch mode")
                    }
                }
            }
        }

    var torchStrength: Int = 0
        set(value) {
            field = value
            executor.execute {
                torchId?.let { id ->
                    runCatching {
                        cm.turnOnTorchWithStrengthLevel(id, value)
                        logger(
                            "Torch strength changed: torchStrength=$value, torchId=$torchId, " +
                                    "maxLevel=$maxLevel, supported=$supported"
                        )
                    }.onFailure {
                        field = 0
                    }
                }
            }
        }

    val supported: Boolean
        get() = _supported
    private var _supported = false

    val maxLevel: Int
        get() = _maxLevel
    private var _maxLevel = 1
    
    val stepSize get() = (maxLevel / STEPS).coerceAtLeast(1)

    var lastStr: Int
        get() = Prefs.getInt(ctx, PREF_KEY, 0)
        set(value) = Prefs.putInt(ctx, PREF_KEY, value)

    var torchLevel: Int
        get() = if (torchOn) _torchLevel else 0
        set(value) {
            _torchLevel = value.coerceIn(0, maxLevel)
            if (_torchLevel == 0) {
                torchOn = false
            } else {
                torchOn = true
                torchStrength = _torchLevel
            }
        }
    private var _torchLevel = 0

    init {
        executor.execute { tryInitCamera() }
    }

    @WorkerThread
    fun tryInitCamera() {
        runCatching {
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                val ok = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val def = c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL)
                val max = c.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL)
                if (ok && def != null && max != null && max > def) {
                    torchId = id
                    _maxLevel = max
                    _supported = true
                    break
                }
            }
        }.onFailure { logger("Camera access failed") }
        logger("Initialized: torchId=$torchId, maxLevel=$maxLevel, supported=$supported")
    }

    fun toggle() {
        torchLevel = when {
            !torchOn -> lastStr.coerceIn(1, maxLevel)
            torchLevel >= maxLevel -> stepSize.coerceAtMost(maxLevel)
            else -> (torchLevel + stepSize).coerceAtMost(maxLevel)
        }
    }

    fun handleLongClick() {
        if (torchOn) {
            lastStr = torchLevel.coerceAtLeast(stepSize)
            torchLevel = 0
        } else {
            torchLevel = lastStr.coerceIn(1, maxLevel)
        }
        logger("onLongPress: lastStr=$lastStr, torchLevel=$_torchLevel, torchOn=$torchOn")
    }

    private fun logger(msg: String) {
        if (SystemProperties.getBoolean("persist.sys.qs.torch_debug", false)) Log.d(TAG, msg)
    }

    companion object {
        private const val TAG = "FlashlightStrengthTile"
        private const val PREF_KEY = "flashlight_strength_level"
        private const val STEPS = 5
    }
}
