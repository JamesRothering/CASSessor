#!/bin/bash
# Copyright DataStax, Inc.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
cd hugo
if command -v zip >/dev/null; then
    zip -r ../hugo.zip *
else
    # no zip command: python's zipfile, which also writes the directory entries that the report extraction needs
    rm -f ../hugo.zip
    python3 -m zipfile -c ../hugo.zip * || exit 1
fi

