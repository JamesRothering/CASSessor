/*
 * Copyright CASSessor contributors.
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

package com.datastax.montecristo.commands

import com.beust.jcommander.JCommander
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class CollectCommandTest {

    private fun parse(vararg args: String): CollectCommand {
        val command = CollectCommand()
        JCommander.newBuilder().addCommand("collect", command).build().parse("collect", *args)
        return command
    }

    @Test
    fun sshOptionsThatStartWithADashAreTakenAfterAnEqualsSign() {
        // the form the README gives: ssh's own options start with a dash, which the parser would otherwise read as an option
        val command = parse("DIR", "--seed", "10.0.0.1", "--ssh-option=-p", "--ssh-option=2222", "--ssh-option=-i", "--ssh-option=/keys/prod")
        assertThat(command.directory).isEqualTo("DIR")
        assertThat(command.sshOptions).containsExactly("-p", "2222", "-i", "/keys/prod")
    }

    @Test
    fun optionsStillTakeASpaceSeparatedValue() {
        val command = parse("DIR", "--hosts", "a,b", "--cql-user", "reader", "--cql-port", "9142", "--cql-ssl")
        assertThat(command.hosts).isEqualTo("a,b")
        assertThat(command.cqlUser).isEqualTo("reader")
        assertThat(command.cqlPort).isEqualTo(9142)
        assertThat(command.cqlSsl).isTrue()
    }
}
