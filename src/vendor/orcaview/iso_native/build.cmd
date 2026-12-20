@echo off
setlocal
rem Run in an x64 MSVC developer prompt. Only the dispatched translation unit uses AVX2.
set "work=%TEMP%\ov-field-%RANDOM%-%RANDOM%"
mkdir "%work%" || exit /b 1
pushd "%work%" || exit /b 1
cl /nologo /std:c++20 /EHsc /MT /O2 /utf-8 /c /arch:AVX2 "%~dp0field_avx2.cpp" || exit /b 1
cl /nologo /std:c++20 /EHsc /MT /O2 /utf-8 /LD /DOV_USE_AVX2 "%~dp0ov_iso.cpp" field_avx2.obj /link /OUT:ov_iso.dll || exit /b 1
copy /y ov_iso.dll "%~dp0ov_iso.dll" >nul || exit /b 1
popd
