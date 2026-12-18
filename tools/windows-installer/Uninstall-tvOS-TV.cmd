@echo off
title tvOS Launcher - Uninstall and Restore Original TV
powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%~dp0TvOsTvInstaller.ps1" -Mode uninstall
if errorlevel 1 (
    echo.
    echo Failed to launch uninstaller. Press any key to close...
    pause >nul
)
