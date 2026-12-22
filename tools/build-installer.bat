@echo off

set RELEASE=2
tools\ninja.bat installer || exit /b 1
