@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1

set "TIMETABLE_JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "TIMETABLE_JAVA=%JAVA_HOME%\bin\java.exe"
if /I "%TIMETABLE_JAVA%"=="java" (
    where.exe java >nul 2>&1
    if errorlevel 1 goto no_java
)

set "TIMETABLE_JAR=school-timetable-1.0.0.jar"
if not exist "%TIMETABLE_JAR%" set "TIMETABLE_JAR=target\school-timetable-1.0.0.jar"
if not exist "%TIMETABLE_JAR%" goto no_jar

echo School Timetable demo: http://127.0.0.1:8080/ ^(default port^)
echo Press Ctrl+C to stop the server.
"%TIMETABLE_JAVA%" -jar "%TIMETABLE_JAR%" --spring.profiles.active=demo
set "TIMETABLE_STATUS=%ERRORLEVEL%"
popd
if not "%TIMETABLE_STATUS%"=="0" pause
exit /b %TIMETABLE_STATUS%

:no_java
echo Java was not found. Install Java 17 or newer and add it to PATH.
goto failure

:no_jar
echo The JAR was not found. Extract the release package or run mvn clean package.

:failure
popd
pause
exit /b 1
