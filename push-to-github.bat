@echo off
chcp 65001 >nul
cd /d "D:\HKUST-Assignment\AIAA4435\AIPhotoCamera-repo"

echo ============================================
echo  推送到 GitHub
echo ============================================
echo.
echo 仓库: https://github.com/Shengyi-Chung/AIPhotoCamera
echo.
echo 本地提交:
git log --oneline -3
echo.
echo 待推送数量:
git rev-list --count origin/main..HEAD
echo.
echo --------------------------------------------
echo  如果弹出登录窗口，请用 GitHub 账号登录
echo --------------------------------------------
echo.

git push origin main

if %errorlevel%==0 (
    echo.
    echo ============================================
    echo  推送成功
    echo ============================================
    echo.
    echo 访问: https://github.com/Shengyi-Chung/AIPhotoCamera
) else (
    echo.
    echo ============================================
    echo  推送失败
    echo ============================================
    echo.
    echo 常见原因:
    echo   1. 未登录 GitHub - 重新运行，在弹窗中登录
    echo   2. 凭据过期 - 打开 控制面板 - 凭据管理器 - Windows 凭据
    echo      删除 git:https://github.com 后重新运行
    echo   3. 网络问题 - 检查能否访问 github.com
)

echo.
pause
