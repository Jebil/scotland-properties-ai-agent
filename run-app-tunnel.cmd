@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-app.ps1" -PublicTunnel %*
