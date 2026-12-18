# Instalação pelo OficinaDiag (e reversão)

Os passos exatos que a receita do OficinaDiag segue para instalar o tvOS-Launcher numa box de
cliente — quase sempre por **TCP**, porque as boxes raramente têm adb por USB. Tudo é reversível;
cada passo que muda algo no equipamento fica registado para a reversão.

ApplicationId: **`pt.oficinaos.tvlauncher`**. As classes Java mantêm o nome original do upstream
(`com.techgenius.tvoslauncher.*`), por isso os componentes nos comandos são sempre
`pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.<Classe>` — a forma abreviada `/.Classe`
**não funciona** com este applicationId.

## 1. Ligar

```
adb connect <ip-da-box>:5555
```

Aceitar a autorização RSA no ecrã da TV na primeira ligação (o cliente confirma na TV).

## 2. Inventário antes de mexer em nada

```
adb shell getprop ro.product.model
adb shell getprop ro.build.version.sdk        # tem de ser ≥ 23
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
adb shell pm list packages -d                 # pacotes já desativados (baseline)
```

Guardar no registo da receita: o launcher atual (componente HOME resolvido) e a lista de pacotes
já desativados — é contra estes valores que a reversão compara.

## 3. Descarregar, verificar, instalar

Descarregar da release etiquetada no GitHub (`braindeadpt/tvOS-LauncherTuga`) **os dois ficheiros**:
`tvos-launcher-<versão>.apk` e `SHA256SUMS`. Verificar antes de instalar:

```
sha256sum -c SHA256SUMS        # ou Get-FileHash no Windows, comparando com o publicado
```

```
adb install tvos-launcher-<versão>.apk
```

## 4. Primeiro arranque e idioma

```
adb shell am start -n pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.SetupActivity
```

Num equipamento com locale pt o assistente arranca em pt-PT; nos restantes em inglês (o idioma
muda-se depois em Definições). A localização por IP para meteorologia/notícias e as permissões
largas (ver secção final) são explicadas ao cliente antes de continuar.

### Extras adb confiáveis — sempre com `force-stop` antes

Os extras de automação (`--ez skip true`, `--es lang pt`, `--ei step N`) só são honrados quando o
launcher consegue provar que o arranque veio do shell adb/root ou da própria app. Isto inclui
Android 7 (API 24–25): a versão atual usa a interface interna correta dessas versões para reconhecer
o uid 2000. Uma app de terceiros que envie os mesmos extras continua a ser ignorada.

Em Android mais antigo não há identidade fiável do chamador num `onNewIntent`; por isso cada comando
com extras tem de ser um arranque inicial novo. A receita faz **sempre** `am force-stop` antes de
cada `am start` com extras:

```
adb shell am force-stop pt.oficinaos.tvlauncher
adb shell am start -n pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.SetupActivity --ez skip true

adb shell am force-stop pt.oficinaos.tvlauncher
adb shell am start -n pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity --es lang pt
```

Não juntar `--es lang` ao arranque com `--ez skip true`: o skip marca a configuração como concluída e
termina imediatamente o assistente. Também não repetir `am start` com extras sem o `force-stop`
intermédio; nesse caso a activity já existe e os extras são deliberadamente ignorados (falha fechada).

## 5. Permissões

A app pede o essencial no próprio assistente. O caminho adb (equivalente ao que a receita aplica):

```
adb shell pm grant pt.oficinaos.tvlauncher android.permission.WRITE_SECURE_SETTINGS
adb shell settings put secure accessibility_enabled 1
adb shell cmd notification allow_listener pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MediaWatchService
```

Acessibilidade — **cirúrgico, nunca destrutivo**: a lista `enabled_accessibility_services` pode já
ter serviços do cliente (noutra box qualquer). Guardar a lista atual no inventário do passo 2 e
**acrescentar** o componente, nunca substituir a lista inteira:

```
adb shell settings get secure enabled_accessibility_services      # guardar o resultado no registo
# se vazio/null:
adb shell settings put secure enabled_accessibility_services pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.PowerService
# se já houver entradas, concatenar com ':' em vez de substituir:
adb shell settings put secure enabled_accessibility_services "<lista-guardada>:pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.PowerService"
```

`WRITE_SECURE_SETTINGS` não pode ser concedido pela própria app — é sempre este passo adb.
Nota: o desligar do ecrã e o temporizador de sono funcionam pelo serviço de acessibilidade;
**não** existe nenhum device admin nesta app (ver nota no fim sobre o `SleepReceiver$Admin`).

## 6. HOME verificado

```
adb shell cmd role add-role-holder --user 0 android.app.role.HOME pt.oficinaos.tvlauncher
adb shell cmd package set-home-activity --user 0 pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity
```

Verificação obrigatória antes de avançar: carregar na tecla Home do comando e confirmar que abre
o tvOS-Launcher (ou `adb shell input keyevent KEYCODE_HOME` e inspeção do ecrã/foco).

## 7. Desativar o launcher de fábrica — um pacote de cada vez

Só depois do passo 6 verificado. É o único passo que pode deixar a box sem ecrã inicial se o
launcher novo falhar, por isso: um pacote de cada vez, com registo de cada um, e teste da tecla
Home entre cada um.

```
adb shell pm disable-user --user 0 <pacote-do-launcher-de-fabrica>
```

Exemplos frequentes: `com.google.android.tvlauncher` (Android TV stock),
`com.google.android.apps.tv.launcherx` (Google TV), launchers Xiaomi/OEM conforme o inventário
do passo 2.

## 8. Debloat opcional

Com a lista revista pelo OficinaOS para aquele modelo (não as listas da comunidade não auditadas):
um pacote de cada vez, tudo registado na receita.

## 9. Reiniciar e testar

```
adb shell reboot
```

Depois do arranque: Home abre o tvOS-Launcher, widgets carregam, apps do cliente presentes.

## Reversão

Tudo se desfaz, pela ordem inversa:

```
# 0. Parar o launcher ANTES de tudo: com o Keep Alive ativo (por omissão), a app em
#    execução observa as concessões e volta a aplicá-las — incluindo o hidden_api_policy —
#    a meio da reversão. Tem de ficar parada até à desinstalação.
adb shell am force-stop pt.oficinaos.tvlauncher

# 1. Reativar todos os pacotes registados no passo 7/8 (um de cada vez)
adb shell pm enable <pacote>

# 2. Repor o HOME no launcher de fábrica
adb shell cmd package set-home-activity --user 0 <launcher-de-fabrica>/<classe>
adb shell cmd role remove-role-holder --user 0 android.app.role.HOME pt.oficinaos.tvlauncher

# 3. Limpar as concessões feitas à app — remover APENAS o componente desta app:
#    repor a lista de acessibilidade guardada no inventário do passo 2/5,
#    nunca limpar a lista inteira às cegas
adb shell settings put secure enabled_accessibility_services "<lista-original-guardada>"
#    (se a lista original era vazia/null: adb shell settings delete secure enabled_accessibility_services)
adb shell cmd notification disallow_listener pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MediaWatchService

# 4. Repor o hidden_api_policy (a configuração adb da app relaxa estes valores;
#    delete = volta ao comportamento de fábrica)
adb shell settings delete global hidden_api_policy
adb shell settings delete global hidden_api_policy_p_apps
adb shell settings delete global hidden_api_policy_pre_p_apps

# 5. Desinstalar
adb uninstall pt.oficinaos.tvlauncher
```

A desinstalação feita pela própria app (Definições → Desinstalar o tvOS-Launcher) já executa os
passos 3 e 4 sozinha quando tem adb disponível; a receita garante-os na mesma para o caso de a
desinstalação ser feita de fora.

## Divulgação ao cliente (ler antes da instalação)

O launcher precisa de permissões largas para fazer o que faz — convém o cliente saber:

- **Acessibilidade** (`PowerService`): remapear a tecla Home, painel de controlo sobre outras apps,
  desligar o ecrã.
- **Notificações** (`MediaWatchService`): o widget Continuar a Ver lê as sessões multimédia.
- **WRITE_SECURE_SETTINGS**: a app repara as próprias permissões sem ter a porta adb sempre aberta.
- **Localização aproximada por IP**: meteorologia e notícias locais sem GPS — a localização é
  estimada pelo endereço de internet, não lida de sensores.
- **Armazenamento**: fundos de ecrã personalizados e o download de atualizações.

## Nota sobre o `SleepReceiver$Admin` (correção de documentação antiga)

Versões antigas da documentação upstream sugeriam
`adb shell dpm set-active-admin .../.SleepReceiver$Admin`. Esse receiver **não existe** no
manifesto — `SleepReceiver` é um `BroadcastReceiver` simples para o temporizador de sono, sem
classe `Admin` e sem `BIND_DEVICE_ADMIN` — e o comando falha sempre. O desligar do ecrã funciona
pela sobreposição do painel de controlo e pelo serviço de acessibilidade, sem device admin.
O comando foi removido da documentação.
