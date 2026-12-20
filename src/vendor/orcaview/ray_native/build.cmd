@echo off
setlocal
rem Run from an x64 Native Tools Command Prompt for Visual Studio.
cl /nologo /std:c++17 /O2 /EHsc /MT /LD "%~dp0trace.cpp" /Fo"%TEMP%\ov_trace.obj" /link /OUT:"%~dp0ov_ray.dll" /IMPLIB:"%TEMP%\ov_trace.lib"
