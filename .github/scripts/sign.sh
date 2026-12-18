#!/bin/sh
# Signs the release outputs in place when the signing secrets are set: APKs with apksigner (after zipalign), the AAB
# with jarsigner. Without them the files stay unsigned and say so in their names. Prints nothing secret.
set -e
out=dist
mkdir -p "$out"
bt="$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)"
signed=no
if [ -n "$OTSVET_KEYSTORE_B64" ] && [ -n "$OTSVET_KEYSTORE_PASSWORD" ] && [ -n "$OTSVET_KEY_ALIAS" ]; then
    printf '%s' "$OTSVET_KEYSTORE_B64" | base64 -d > "$RUNNER_TEMP/otsvet.jks"
    signed=yes
fi
key_pass="${OTSVET_KEY_PASSWORD:-$OTSVET_KEYSTORE_PASSWORD}"
for apk in app/build/outputs/apk/*/release/*.apk; do
    flavor=$(basename "$(dirname "$(dirname "$apk")")")
    name="otsvet-$flavor-$VERSION"
    if [ "$signed" = yes ]; then
        "$bt/zipalign" -f -p 4 "$apk" "$RUNNER_TEMP/aligned.apk"
        "$bt/apksigner" sign --ks "$RUNNER_TEMP/otsvet.jks" --ks-key-alias "$OTSVET_KEY_ALIAS" \
            --ks-pass env:OTSVET_KEYSTORE_PASSWORD --key-pass "pass:$key_pass" \
            --out "$out/$name.apk" "$RUNNER_TEMP/aligned.apk"
        "$bt/apksigner" verify "$out/$name.apk"
    else
        cp "$apk" "$out/$name-unsigned.apk"
    fi
done
for aab in app/build/outputs/bundle/*Release/*.aab; do
    [ -f "$aab" ] || continue
    flavor=$(basename "$(dirname "$aab")" | sed 's/Release$//')
    name="otsvet-$flavor-$VERSION"
    if [ "$signed" = yes ]; then
        cp "$aab" "$out/$name.aab"
        jarsigner -keystore "$RUNNER_TEMP/otsvet.jks" -storepass:env OTSVET_KEYSTORE_PASSWORD \
            -keypass "$key_pass" "$out/$name.aab" "$OTSVET_KEY_ALIAS" > /dev/null
    else
        cp "$aab" "$out/$name-unsigned.aab"
    fi
done
rm -f "$RUNNER_TEMP/otsvet.jks" "$RUNNER_TEMP/aligned.apk"
(cd "$out" && sha256sum * > SHA256SUMS)
echo "signed=$signed" >> "$GITHUB_OUTPUT"
ls -l "$out"
