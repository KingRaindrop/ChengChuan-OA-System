@echo off
setlocal
cd /d "%~dp0"
echo OAS local pilot - synthetic data only
echo Open http://127.0.0.1:18080/ after the application starts.
echo Press Ctrl+C here to stop.
java -cp "lib/*" com.group.oa.OaApplication --server.address=127.0.0.1 --server.port=18080
if errorlevel 1 (
  echo Please check that Java 17 or newer is on PATH and port 18080 is available.
  pause
  exit /b 1
)
