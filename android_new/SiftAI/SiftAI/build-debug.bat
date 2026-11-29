@echo off
setlocal enableextensions
rem =====================================================================
rem  SiftAI Android build - the ONLY supported command-line entry point.
rem  Every value below is hard-won; read BUILD-ENV.md before changing any.
rem  ASCII-only on purpose so it behaves the same under GBK and UTF-8.
rem
rem  Usage:  build-debug.bat                  -> assembleDebug
rem          build-debug.bat clean            -> clean
rem          build-debug.bat assembleRelease  -> any gradle task / option
rem =====================================================================

title SiftAI build

set "JAVA_HOME=D:\Android\Android Studio\jbr"
set "ANDROID_HOME=D:\Android\Sdk"
set "ANDROID_SDK_ROOT=D:\Android\Sdk"
rem  Must override the system-wide value (D:\Android\.gradle) - it is read-only
rem  for non-elevated processes. See BUILD-ENV.md pit 2.
set "GRADLE_USER_HOME=C:\Users\Administrator\.gradle"
rem  Do NOT use gradlew.bat: its distributionSha256Sum does not match the
rem  Tencent mirror zip and the wrapper aborts. See BUILD-ENV.md pit 1.
set "GRADLE_EXE=D:\Android\.gradle\wrapper\dists\gradle-9.2.1-bin\2t0n5ozlw9xmuyvbp7dnzaxug\gradle-9.2.1\bin\gradle.bat"
set "APK=%~dp0app\build\outputs\apk\debug\app-debug.apk"

set "ARGS=%*"
if "%ARGS%"=="" set "ARGS=assembleDebug --console=plain"

rem ------------------------------- preflight -------------------------------
if not exist "%JAVA_HOME%\bin\java.exe" (
    echo [FAIL] JDK not found at "%JAVA_HOME%\bin\java.exe"
    echo        Do not go hunting for another JDK. Read BUILD-ENV.md section 1.
    exit /b 2
)
if not exist "%GRADLE_EXE%" (
    echo [FAIL] Gradle 9.2.1 not found at "%GRADLE_EXE%"
    echo        Do NOT run gradlew.bat ^(its checksum verification is broken^).
    echo        Read BUILD-ENV.md section 2 pit 1 for how to recover.
    exit /b 2
)
if not exist "%ANDROID_HOME%\platforms\android-34\android.jar" (
    echo [FAIL] Android SDK platform 34 missing under "%ANDROID_HOME%"
    exit /b 2
)

echo [env] JAVA_HOME         = %JAVA_HOME%
echo [env] ANDROID_HOME      = %ANDROID_HOME%
echo [env] GRADLE_USER_HOME  = %GRADLE_USER_HOME%
echo [env] GRADLE            = %GRADLE_EXE%
echo [env] TASK              = %ARGS%
echo.

pushd "%~dp0"
call "%GRADLE_EXE%" %ARGS%
set "RC=%ERRORLEVEL%"
popd

echo.
if not "%RC%"=="0" (
    echo [FAIL] BUILD FAILED with exit code %RC%
    echo        Copy the text after "* What went wrong:" verbatim into your report.
    echo        Check BUILD-ENV.md section 2 for pits 1-5 before retrying.
    echo        Same error twice ^= change hypothesis, or stop and ask.
    endlocal & exit /b %RC%
)

echo [OK] gradle exited 0.
set "SHOWAPK=0"
echo %ARGS% | findstr /i /c:"assemble" >nul && set "SHOWAPK=1"

if "%SHOWAPK%"=="1" goto :checkapk
echo      task does not assemble an APK - nothing to report.
goto :done

:checkapk
if not exist "%APK%" (
    echo      [WARN] assemble exited 0 but app-debug.apk is missing.
    echo             Do NOT report this as a successful build.
    goto :done
)
for %%F in ("%APK%") do (
    echo      app\build\outputs\apk\debug\app-debug.apk
    echo      %%~zF bytes   %%~tF
)

:done
endlocal & exit /b 0
