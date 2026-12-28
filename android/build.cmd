@echo off
rem Builds SelfChat.apk. Set ANDROID_TOOLS if your tools are somewhere else.
if "%ANDROID_TOOLS%"=="" set ANDROID_TOOLS=D:\AndroidTools
set JAVA_HOME=%ANDROID_TOOLS%\jdk
set ANDROID_HOME=%ANDROID_TOOLS%\sdk
set ANDROID_USER_HOME=%ANDROID_TOOLS%\user
set GRADLE_USER_HOME=%ANDROID_TOOLS%\gradle-cache
cd /d "%~dp0"
call "%ANDROID_TOOLS%\gradle\bin\gradle.bat" --console=plain -q assembleRelease || exit /b 1
copy /y app\build\outputs\apk\release\app-release.apk ..\SelfChat.apk >nul
echo Built SelfChat.apk
