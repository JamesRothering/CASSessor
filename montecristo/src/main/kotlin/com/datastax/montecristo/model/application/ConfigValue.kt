/*
 * Copyright DataStax, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.datastax.montecristo.model.application

data class ConfigValue (val isSet : Boolean, val defaultValue : String, val value : String, val units : String = "", val configSetting: String = "") {

    // The value as it was written in the yaml (e.g. "50" or "400MiB/s"), used for display only.
    // It is deliberately not a constructor parameter so that it does not take part in equals(): two nodes
    // that are configured with the same quantity written differently are still consistent.
    var display: String = ""

    fun getDisplayValue() : String = if (display.isNotEmpty()) display else getConfigValue()

    fun getConfigValue() : String {
        return if (isSet) {
            value
        } else {
            defaultValue
        }
    }
}