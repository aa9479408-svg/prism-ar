const fs = require('fs');
const path = require('path');

const androidRoot = path.join(__dirname, '..', 'android', 'app', 'src', 'main');
const manifestPath = path.join(androidRoot, 'AndroidManifest.xml');
const javaTarget = path.join(androidRoot, 'java', 'com', 'prismstudio', 'prismar', 'MainActivity.java');
const javaSource = path.join(__dirname, '..', 'android-patches', 'MainActivity.java');

// 1. Patch AndroidManifest.xml with Camera, Vibrate, WakeLock & Portrait lock
if (fs.existsSync(manifestPath)) {
  let manifest = fs.readFileSync(manifestPath, 'utf8');
  const additions = [
    '<uses-permission android:name="android.permission.CAMERA" />',
    '<uses-permission android:name="android.permission.VIBRATE" />',
    '<uses-permission android:name="android.permission.WAKE_LOCK" />',
    '<uses-feature android:name="android.hardware.camera" android:required="false" />'
  ];

  const missing = additions.filter(tag => !manifest.includes(tag));
  if (missing.length > 0) {
    manifest = manifest.replace('<application', missing.join('\n    ') + '\n\n    <application');
  }

  // Lock screen orientation to portrait for best AR shooting experience
  if (!manifest.includes('android:screenOrientation=')) {
    manifest = manifest.replace(
      'android:name=".MainActivity"',
      'android:name=".MainActivity"\n            android:screenOrientation="portrait"'
    );
  }

  fs.writeFileSync(manifestPath, manifest, 'utf8');
  console.log('[OK] AndroidManifest.xml patched.');
} else {
  console.error('[ERR] AndroidManifest.xml not found. Run npx cap add android first.');
  process.exit(1);
}

// 2. Patch MainActivity.java for WebView Camera Permission
fs.mkdirSync(path.dirname(javaTarget), { recursive: true });
fs.copyFileSync(javaSource, javaTarget);
console.log('[OK] MainActivity.java patched for AR camera support.');

// 3. Install Custom Geometric Halal App Icons cleanly
const patchResDir = path.join(__dirname, '..', 'android-patches', 'res');
const targetResDir = path.join(androidRoot, 'res');

// Remove default adaptive icon XML so Android displays our crisp custom PNG icon
const anydpiDir = path.join(targetResDir, 'mipmap-anydpi-v26');
if (fs.existsSync(anydpiDir)) {
  fs.rmSync(anydpiDir, { recursive: true, force: true });
}

for (const folder of fs.readdirSync(patchResDir)) {
  const srcFolder = path.join(patchResDir, folder);
  const dstFolder = path.join(targetResDir, folder);
  fs.mkdirSync(dstFolder, { recursive: true });
  for (const file of fs.readdirSync(srcFolder)) {
    fs.copyFileSync(path.join(srcFolder, file), path.join(dstFolder, file));
  }
}
console.log('[OK] Custom geometric app icons installed.');
