@echo off
rem Uses the Java that comes with RuneLite. RuneLite only side-loads with -ea.
cd /d "%~dp0"
set "JAVA=%LOCALAPPDATA%\RuneLite\jre\bin\java.exe"
if not exist "%JAVA%" set "JAVA=java"
"%JAVA%" -ea -jar runeprofile-dev-client.jar
pause
