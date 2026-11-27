@echo off
cd /d "D:\HKUST-Assignment\AIAA4435\AIPhotoCamera-repo"

echo ============================================
echo   Push to GitHub
echo ============================================
echo.
echo Repo: https://github.com/Shengyi-Chung/AIPhotoCamera
echo.
echo Local commits:
git log --oneline -4
echo.
echo Commits not yet pushed:
git rev-list --count origin/main..HEAD
echo.
echo --------------------------------------------
echo   If a login window appears, sign in to GitHub
echo --------------------------------------------
echo.

git push origin main

if %errorlevel%==0 (
    echo.
    echo ============================================
    echo   PUSH SUCCEEDED
    echo ============================================
    echo.
    echo Open: https://github.com/Shengyi-Chung/AIPhotoCamera
) else (
    echo.
    echo ============================================
    echo   PUSH FAILED
    echo ============================================
    echo.
    echo Possible causes:
    echo   1. Not signed in - run again, sign in in the popup
    echo   2. Expired credential - open Credential Manager
    echo      (Control Panel - Credential Manager - Windows Credentials)
    echo      delete "git:https://github.com" and run again
    echo   3. Network issue - check github.com is reachable
)

echo.
pause
