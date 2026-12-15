@echo off
rem jrsctl launcher (Windows). Uses the bundled runtime; no JDK or JAVA_HOME needed.
rem JRSCTL_JAVA_OPTS: extra JVM options (optional).
rem After Ctrl-C, cmd.exe may ask "Terminate batch job (Y/N)?" once jrsctl has already cancelled
rem and exited 5; the run is finished either way. Schedulers and scripts that need exit code 5
rem should run runtime\bin\java.exe -jar lib\jrsctl.jar directly (operator guide, Exit codes; #33).
setlocal
rem JRSCTL_JAVA_OPTS is the only way into the bundled JVM (ADR-0008): the options a host sets for
rem its own JVMs must not change how jrsctl runs.
set "JAVA_TOOL_OPTIONS="
set "_JAVA_OPTIONS="
set "JDK_JAVA_OPTIONS="
rem A launcher copied away from its install (onto the PATH, say) has no runtime beside it. Say so
rem and exit 2, not the 3 cmd.exe would end with, which jrsctl uses for "failed and rolled back".
if not exist "%~dp0..\runtime\bin\java.exe" goto missing
if not exist "%~dp0..\lib\jrsctl.jar" goto missing
"%~dp0..\runtime\bin\java.exe" %JRSCTL_JAVA_OPTS% -jar "%~dp0..\lib\jrsctl.jar" %*
exit /b %ERRORLEVEL%
:missing
echo jrsctl: the Java runtime or lib\jrsctl.jar is missing beside this launcher; run it from the bin directory of the unpacked archive, and do not copy it elsewhere 1>&2
exit /b 2
