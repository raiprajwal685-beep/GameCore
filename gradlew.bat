@echo off
setlocal
set V=8.13
set B=%USERPROFILE%\.gradle\gamecore-wrapper
set G=%B%\gradle-%V%\bin\gradle.bat
if not exist "%G%" powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; Invoke-WebRequest 'https://services.gradle.org/distributions/gradle-%V%-bin.zip' -OutFile '%B%\g.zip'; Expand-Archive -Force '%B%\g.zip' '%B%'"
if errorlevel 1 exit /b 1
call "%G%" %*
