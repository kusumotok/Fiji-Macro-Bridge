@echo off
setlocal enabledelayedexpansion

REM Build a Windows release bundle for Fiji Macro Bridge.
REM Run this from the repository root in a regular cmd.exe session.

set ROOT=%~dp0..
pushd "%ROOT%" >nul

set VENV_DIR=.venv-release
set RELEASE_DIR=release\windows-x64
set RELEASE_ZIP=release\fiji-macro-bridge-windows-x64.zip
set DIST_EXE=dist\fiji-mcp-server.exe
set JAR_FILE=plugin\target\Fiji_Macro_Bridge.jar
set SERVER_DIR=server
if not defined PYTHON_LAUNCHER set PYTHON_LAUNCHER=py -3.14
set PYTHONUTF8=1
set PYTHONIOENCODING=utf-8

if not exist "%VENV_DIR%\Scripts\python.exe" (
    %PYTHON_LAUNCHER% -m venv "%VENV_DIR%" || goto :fail
)

call "%VENV_DIR%\Scripts\activate.bat" || goto :fail

REM A one-file executable ships the interpreter itself. Do not silently
REM reuse Windows Python 3.11.9 or another unpatched build environment.
python -c "import sys; sys.exit(0 if sys.version_info[:2] == (3,14) and sys.version_info[:3] >= (3,14,11) else 'Release build requires security-patched Python 3.14.11 or later 3.14.x; recreate .venv-release with the patched runtime')" || goto :fail

python -m pip install --upgrade pip || goto :fail
python -m pip install -r "%SERVER_DIR%\requirements-build.txt" || goto :fail

if exist build rmdir /s /q build
if exist dist rmdir /s /q dist
if exist "%RELEASE_DIR%" rmdir /s /q "%RELEASE_DIR%"
if exist "%RELEASE_ZIP%" del /f /q "%RELEASE_ZIP%"

python -m pip freeze > requirements-lock.txt || goto :fail
pip-licenses --format=markdown --with-urls --with-license-file --no-license-path > PYTHON_BUNDLE_LICENSES.md || goto :fail

REM The executable also redistributes CPython and its bundled libraries.
python -c "from pathlib import Path; import sys, ssl, pyexpat, zlib; p=Path(sys.base_prefix)/'LICENSE.txt'; assert p.is_file(), 'CPython runtime license missing'; f=open('PYTHON_BUNDLE_LICENSES.md','a',encoding='utf-8'); print('\n## Bundled CPython runtime and licenses\n\nPython',sys.version.split()[0],'/ '+ssl.OPENSSL_VERSION+'/ '+pyexpat.EXPAT_VERSION+'/ zlib '+zlib.ZLIB_RUNTIME_VERSION+'\n',file=f); print(p.read_text(encoding='utf-8'),file=f); f.close()" || goto :fail

pyinstaller --clean "%SERVER_DIR%\fiji_mcp_macro.spec" || goto :fail

REM Always rebuild the Java plugin so the packaged EXE cannot pair with a stale JAR.
pushd plugin >nul
call mvn package || goto :fail_plugin
popd >nul

if not exist "%DIST_EXE%" (
    echo Missing built executable: %DIST_EXE%
    goto :fail
)

if not exist "%JAR_FILE%" (
    echo Missing plugin jar: %JAR_FILE%
    goto :fail
)

mkdir "%RELEASE_DIR%" || goto :fail
copy /y "%DIST_EXE%" "%RELEASE_DIR%\fiji-mcp-server.exe" >nul || goto :fail
copy /y "%JAR_FILE%" "%RELEASE_DIR%\Fiji_Macro_Bridge.jar" >nul || goto :fail
copy /y "scripts\install_windows.ps1" "%RELEASE_DIR%\install_windows.ps1" >nul || goto :fail
copy /y "scripts\install_windows.bat" "%RELEASE_DIR%\install.bat" >nul || goto :fail
copy /y "scripts\setup_clients.ps1" "%RELEASE_DIR%\setup_clients.ps1" >nul || goto :fail
copy /y "scripts\setup_clients.bat" "%RELEASE_DIR%\setup_clients.bat" >nul || goto :fail
copy /y "scripts\uninstall_windows.ps1" "%RELEASE_DIR%\uninstall_windows.ps1" >nul || goto :fail
copy /y "scripts\uninstall_windows.bat" "%RELEASE_DIR%\uninstall.bat" >nul || goto :fail
copy /y "LICENSE" "%RELEASE_DIR%\LICENSE.txt" >nul || goto :fail
copy /y "THIRD_PARTY_NOTICES.md" "%RELEASE_DIR%\THIRD_PARTY_NOTICES.md" >nul || goto :fail
copy /y "PYTHON_BUNDLE_LICENSES.md" "%RELEASE_DIR%\PYTHON_BUNDLE_LICENSES.md" >nul || goto :fail
copy /y "requirements-lock.txt" "%RELEASE_DIR%\requirements-lock.txt" >nul || goto :fail

powershell -NoProfile -Command "Compress-Archive -Path '%RELEASE_DIR%' -DestinationPath '%RELEASE_ZIP%' -Force" || goto :fail

echo.
echo Windows release bundle created in %RELEASE_DIR%
echo Release zip created at %RELEASE_ZIP%
goto :done

:fail_plugin
popd >nul

:fail
echo.
echo Build failed.
exit /b 1

:done
popd >nul
endlocal
