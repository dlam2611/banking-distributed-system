@echo off
echo Generating SSL/TLS Certificates for Banking System...

REM 1. Tao server keystore
keytool -genkeypair -alias bankserver -keyalg RSA -keysize 2048 -validity 365 ^
  -keystore server.keystore -storepass bankpass123 -keypass bankpass123 ^
  -dname "CN=bankserver, OU=IT, O=Bank, L=Hanoi, C=VN"

REM 2. Xuat public certificate
keytool -exportcert -alias bankserver -keystore server.keystore -storepass bankpass123 -file server.cer

REM 3. Import public certificate vao client truststore
keytool -importcert -alias bankserver -file server.cer -keystore client.truststore -storepass clientpass123 -noprompt

echo Certificates generated successfully: server.keystore, client.truststore

