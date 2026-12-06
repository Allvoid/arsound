@echo off
rem Builds the patches, patches the SoundCloud APK and installs it next to the original app.
rem Usage: build-and-install.cmd [phone or emu] [china] [arm64] [apiNN]. Without phone or emu the APK goes to every
rem connected device.
rem "china" builds Arsound for Chinese firmware: under the package of a Chinese music player, which the control centre
rem player of vivo (and other firmwares with such a list) shows without any setup. It installs next to the usual build.
rem "arm64" builds from the SoundCloud APK with phone libraries only: the smaller APK posted in the Telegram channel.
rem "apiNN" (for example api29) is an experiment: the APK installs on Android from API level NN, below SoundCloud's 12L.
rem Local files (APK, tools, signing key) live in the "local" folder, which is not committed.
setlocal
rem The patch names are in Russian.
chcp 65001 >nul
cd /d "%~dp0"
set "TARGET="
set "VARIANT="
set "ABI="
set "MINSDK="
:arguments
if "%~1"=="" goto arguments_done
set "ARG=%~1"
if /i "%~1"=="phone" (
  set "TARGET=phone"
) else if /i "%~1"=="emu" (
  set "TARGET=emu"
) else if /i "%~1"=="china" (
  set "VARIANT=china"
) else if /i "%~1"=="arm64" (
  set "ABI=arm64"
) else if /i "%ARG:~0,3%"=="api" (
  set "MINSDK=%ARG:~3%"
) else (
  echo Unknown argument "%~1". Use phone or emu, or nothing for every connected device, china, arm64 and apiNN.
  exit /b 1
)
shift
goto arguments
:arguments_done

rem Signing works only under this JDK: under others (Oracle 21.0.5, 18) revanced-cli fails with "Invalid password for keystore
rem entry Arsound" although the password is right. So it is used even when JAVA_HOME already points somewhere else.
set "SIGN_JDK=C:\Program Files\Eclipse Adoptium\jdk-21.0.6.7-hotspot"
if exist "%SIGN_JDK%\bin\java.exe" set "JAVA_HOME=%SIGN_JDK%"
if not defined JAVA_HOME set "JAVA_HOME=%SIGN_JDK%"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
set "APK_IN=local\apk\soundcloud-2026.12.03-merged.apk"
set "APK_OUT=local\out\arsound-2026.12.03"
if "%ABI%"=="arm64" (
  set "APK_IN=local\apk\soundcloud-2026.12.03-arm64-merged.apk"
  set "APK_OUT=%APK_OUT%-arm64"
)
set "PACKAGE_ARGS="
rem KuGou Concept: on the vivo list as a plain media session app (not a "cooperate" one), and on the lists of
rem OPPO and realme firmware too. Russian-speaking users hardly ever have it, and an app cannot share a package.
if "%VARIANT%"=="china" (
  set "APK_OUT=%APK_OUT%-china"
  set "PACKAGE_ARGS=-e "Change package name" -O "Package name=com.kugou.viper""
)
set "MINSDK_ARGS="
if defined MINSDK (
  set "APK_OUT=%APK_OUT%-api%MINSDK%"
  set "MINSDK_ARGS=-e "Lower minimum Android version" -O "Min SDK=%MINSDK%""
)
set "APK_OUT=%APK_OUT%.apk"
rem The Arsound signing key: a BKS keystore with the entry "Arsound" (certificate CN=Arsound). The keystore and the
rem entry share one password, kept in a local file next to it. See BUILDING.md for how to create them.
set "KEYSTORE=local\arsound.keystore"
if not exist "%KEYSTORE%" (
  echo Missing %KEYSTORE%. See BUILDING.md: the signing key.
  exit /b 1
)
set /p KEYSTORE_PASSWORD=<"local\arsound.keystore.password"

if not exist "%APK_IN%" (
  echo Missing %APK_IN%. See README: "Getting the SoundCloud APK".
  exit /b 1
)

rem GitHub Packages access for the ReVanced Gradle plugin (token needs read:packages).
for /f "delims=" %%t in ('gh auth token') do set "ORG_GRADLE_PROJECT_githubPackagesPassword=%%t"
for /f "delims=" %%u in ('gh api user --jq .login') do set "ORG_GRADLE_PROJECT_githubPackagesUsername=%%u"

call "%~dp0gradlew.bat" :patches:buildAndroid --console=plain || exit /b 1

rem The patches file carries the version from gradle.properties in its name.
for /f "tokens=2 delims== " %%v in ('findstr /r /c:"^version *=" gradle.properties') do set "ARSOUND_VERSION=%%v"
set "RVP=patches\build\libs\patches-%ARSOUND_VERSION%.rvp"
if not exist "%RVP%" (
  echo Missing patch bundle %RVP%
  exit /b 1
)

rem The "Arsound: ..." groups include every patch of this project, with the options they need.
"%JAVA_HOME%\bin\java.exe" -jar local\tools\revanced-cli-6.0.0-all.jar patch ^
  -p "%RVP%" -b --exclusive ^
  -e "Arsound: основа" ^
  -e "Arsound: без лишнего" ^
  -e "Arsound: скачивание" ^
  -e "Arsound: своя музыка" ^
  -e "Arsound: мгновенные плейлисты" ^
  -e "Arsound: сеть и батарея" ^
  -e "Arsound: без дубликатов" ^
  -e "Arsound: плеер" ^
  %PACKAGE_ARGS% %MINSDK_ARGS% ^
  --keystore "%KEYSTORE%" --keystore-password=%KEYSTORE_PASSWORD% ^
  --keystore-entry-alias=Arsound --keystore-entry-password=%KEYSTORE_PASSWORD% --signer Arsound -t local\out\tmp ^
  -o "%APK_OUT%" "%APK_IN%" > local\out\patch.log 2>&1
set "PATCH_EXIT=%errorlevel%"
type local\out\patch.log
if not "%PATCH_EXIT%"=="0" exit /b 1
rem revanced-cli still saves the APK when some patches fail; such an APK must not be installed.
findstr /c:"SEVERE:" local\out\patch.log >nul && (
  echo Some patches failed, nothing is installed. See local\out\patch.log.
  exit /b 1
)

set "ADB=adb"
if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
set "INSTALLED="
set "FAILED="
for /f "skip=1 tokens=1,2" %%a in ('"%ADB%" devices') do if "%%b"=="device" call :install %%a
if defined FAILED exit /b 1
if not defined INSTALLED (
  echo No connected device for this target. The APK is in %APK_OUT%.
  exit /b 1
)
exit /b 0

rem Installs the APK on one device, if it matches the target: "emu" is any emulator, "phone" is anything else.
:install
set "SERIAL=%~1"
if /i "%TARGET%"=="emu" if /i not "%SERIAL:~0,9%"=="emulator-" exit /b 0
if /i "%TARGET%"=="phone" if /i "%SERIAL:~0,9%"=="emulator-" exit /b 0
echo Installing on %SERIAL%
rem Install for the main user only, otherwise some firmwares also install a copy into a second profile.
"%ADB%" -s %SERIAL% install -r --user 0 "%APK_OUT%" || set "FAILED=1"
set "INSTALLED=1"
exit /b 0
