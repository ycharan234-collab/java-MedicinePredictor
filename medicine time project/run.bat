@echo off
setlocal
cd /d "%~dp0"
if not exist bin mkdir bin
javac -d bin src\MedicineReminderServer.java
java -cp bin MedicineReminderServer
endlocal
