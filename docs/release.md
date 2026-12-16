# Build de release (só o dono)

Guia passo a passo para produzir um APK de release assinado com a chave do dono e publicá-lo no
GitHub Releases. A chave de release **nunca** entra no repo: vive em
`C:\Users\Braindead\chaves-release\tvlauncher-release.jks` (fora de qualquer repo), com cópias de
segurança fora do PC. Nenhum agente cria, lê ou copia a chave ou a palavra-passe.

## Impressão digital esperada (pública)

O build de release é **recusado** se o certificado da assinatura não tiver exatamente este SHA-256
(o valor também está escrito como constante em `build.sh` e `build.ps1`):

```
40:2A:88:D5:9F:FB:D6:3E:3F:EF:4B:5B:ED:20:76:A5:72:AB:40:0B:4B:F6:52:66:79:5C:73:02:B4:F1:6C:FD
```

A comparação normaliza (minúsculas, sem «:» nem espaços), tal como o `apksigner` mostra.

## Passos

### 1. Escolher a versão

`versionCode` é um inteiro sempre crescente (o Android exige que cada atualização tenha um número
maior que o instalado); `versionName` é o texto visível. Edita os valores por omissão nos scripts
ou, melhor, passa-os por variável de ambiente:

```powershell
$env:VERSION_CODE = "19"
$env:VERSION_NAME = "2.3.1"
```

### 2. Build (Windows, PowerShell)

```powershell
cd C:\Users\Braindead\Documents\tvOS-LauncherTuga
$env:ANDROID_HOME = "C:\Users\Braindead\Documents\android-sdk"   # se ainda não estiver definido
$env:RELEASE_KEYSTORE = "C:\Users\Braindead\chaves-release\tvlauncher-release.jks"
.\build.ps1
```

- O script pede a palavra-passe com `Read-Host -AsSecureString` (não fica no histórico) e passa-a
  ao `apksigner` apenas no ambiente do processo filho. Em alternativa, define
  `$env:RELEASE_KEYSTORE_PASS` antes e apaga-a no fim da sessão.
- O alias por omissão é `tvlauncher-release` (muda-se com `$env:RELEASE_KEY_ALIAS`).
- Se a palavra-passe estiver errada, o `apksigner` falha e o build para — não sai APK nenhum.
- Se a keystore ou o alias forem outros, o certificado não bate com a impressão digital esperada:
  o build é **recusado** e o APK apagado. Isto é de propósito — um release com a chave errada
  seria inútil (não atualizaria nenhum equipamento) e perigoso de distribuir.

### 3. Resultado

```
release\tvos-launcher-<versionName>.apk
release\SHA256SUMS
```

O `SHA256SUMS` está no formato clássico do `sha256sum` (`<hash>  <nome>`) e pode ser verificado
por qualquer pessoa com `sha256sum -c` ou `Get-FileHash`. **É obrigatório publicá-lo junto com o
APK**: o atualizador da app recusa instalar qualquer APK cujo hash não bata com o publicado.

### 4. Verificação final (opcional mas recomendada)

```powershell
& "$env:ANDROID_HOME\build-tools\34.0.0\apksigner.bat" verify --print-certs release\tvos-launcher-<versionName>.apk
```

Confirma que o `SHA-256 digest` é exatamente o valor esperado acima.

### 5. Publicar no GitHub Releases

```powershell
gh release create v<versionName> --repo braindeadpt/tvOS-LauncherTuga `
    --title "v<versionName>" --notes "<notas da versão>" `
    release\tvos-launcher-<versionName>.apk release\SHA256SUMS
```

- A tag (`v2.3.1`, etc.) é o que a app compara com a versão instalada — mantém o formato `vX.Y.Z`.
- Anexa **sempre os dois ficheiros**: o APK e o `SHA256SUMS`.

### 6. Equipamentos com builds antigas

O `applicationId` mudou para `pt.oficinaos.tvlauncher`: instalações antigas do fork
(`com.techgenius.tvoslauncher`, assinadas com a debug key) **não** são atualizadas por este APK —
são outra app para o Android. Nesses equipamentos: exportar definições se interessar, desinstalar
a app antiga (`adb uninstall com.techgenius.tvoslauncher`) e instalar a release nova. Depois
disso, todas as atualizações futuras assinadas com a mesma chave instalam por cima, sem perda de
definições.

## Build de desenvolvimento

Sem `RELEASE_KEYSTORE` definido, os scripts produzem `build\tvos-launcher-debug.apk` assinado com
a `debug.keystore` local (criada automaticamente, nunca commitada). Serve para testes; não usar em
equipamentos de clientes nem publicar.
