const fs = require('fs');
const path = require('path');

const androidRoot = path.join(__dirname, '..', 'android', 'app', 'src', 'main');
const manifestPath = path.join(androidRoot, 'AndroidManifest.xml');
const javaTarget = path.join(androidRoot, 'java', 'com', 'esmail', 'esmailar', 'MainActivity.java');
const javaSource = path.join(__dirname, '..', 'android-patches', 'MainActivity.java');

let manifest = fs.readFileSync(manifestPath, 'utf8');
const perms = [
  '<uses-permission android:name="android.permission.INTERNET" />',
  '<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />',
  '<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />',
  '<uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />',
  '<uses-permission android:name="android.permission.CAMERA" />',
  '<uses-permission android:name="android.permission.VIBRATE" />',
  '<uses-permission android:name="android.permission.WAKE_LOCK" />',
  '<uses-feature android:name="android.hardware.camera" android:required="false" />',
  '<uses-feature android:name="android.hardware.sensor.gyroscope" android:required="false" />'
];
const missing = perms.filter(p => !manifest.includes(p));
if (missing.length > 0) {
  manifest = manifest.replace('<application', missing.join('\n    ') + '\n\n    <application');
}
if (!manifest.includes('android:usesCleartextTraffic=')) {
  manifest = manifest.replace('<application', '<application\n        android:usesCleartextTraffic="true"\n        android:hardwareAccelerated="true"');
}
if (!manifest.includes('android:screenOrientation=')) {
  manifest = manifest.replace('android:name=".MainActivity"', 'android:name=".MainActivity"\n            android:screenOrientation="sensorLandscape"');
} else {
  manifest = manifest.replace(/android:screenOrientation="[^"]*"/, 'android:screenOrientation="sensorLandscape"');
}
fs.writeFileSync(manifestPath, manifest, 'utf8');

fs.mkdirSync(path.dirname(javaTarget), { recursive: true });
fs.copyFileSync(javaSource, javaTarget);

const patchResDir = path.join(__dirname, '..', 'android-patches', 'res');
const targetResDir = path.join(androidRoot, 'res');
const anydpiDir = path.join(targetResDir, 'mipmap-anydpi-v26');
if (fs.existsSync(anydpiDir)) fs.rmSync(anydpiDir, { recursive: true, force: true });

for (const folder of fs.readdirSync(patchResDir)) {
  const srcFolder = path.join(patchResDir, folder);
  const dstFolder = path.join(targetResDir, folder);
  fs.mkdirSync(dstFolder, { recursive: true });
  for (const file of fs.readdirSync(srcFolder)) {
    fs.copyFileSync(path.join(srcFolder, file), path.join(dstFolder, file));
  }
}
console.log('[OK] Esmail AR v5 Tactical Warfare patched cleanly.');
