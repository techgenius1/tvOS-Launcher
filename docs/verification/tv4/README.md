# TV-4a — evidência de verificação

Emuladores Android TV x86 de 1 GB (`tv3api24` = API 24/Android 7, `tv3api28` = API 28/Android 9),
build de desenvolvimento desta branch, dezembro 2025.

## 1. HOME predefinido — matriz medida nos dois emuladores

Objetivo: provar a receita adb que o instalador do OficinaDiag vai usar, na ordem
`force-stop → am start com extras → definir HOME → tecla Home abre o TV Bela`.

### API 24 (Android 7)

| passo | comando | resultado medido |
|---|---|---|
| role | `cmd role add-role-holder --user 0 android.app.role.HOME pt.oficinaos.tvlauncher` | `Can't find service: role` — o serviço não existe |
| set-home | `cmd package set-home-activity --user 0 pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity` | sem erro (RC=0), preferência visível em `dumpsys package preferred-activities`, **mas a tecla Home continuou a abrir `com.google.android.leanbacklauncher`** |
| pm set-home | `pm set-home-activity --user 0 …` | `Error: unknown command 'set-home-activity'` |
| desativar stock | `pm disable-user --user 0 com.google.android.leanbacklauncher` | **tecla Home passou a abrir `pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity`** — ver `home-api24-after-recipe.png` |
| reversão | `pm enable com.google.android.leanbacklauncher` | stock volta a ser o HOME |

### API 28 (Android 9)

| passo | comando | resultado medido |
|---|---|---|
| role | `cmd role add-role-holder …` | `Can't find service: role` |
| set-home | `cmd package set-home-activity --user 0 …` | devolve `Success`, **mas a tecla Home continuou a abrir `com.google.android.tvlauncher`** |
| desativar stock | `pm disable-user --user 0 com.google.android.tvlauncher` | **tecla Home passa a abrir o TV Bela** |
| reversão | `pm enable com.google.android.tvlauncher` | stock volta imediatamente a ser o HOME, mesmo com a preferência registada |

### Descoberta sobre a ordem da receita

Com o TV Bela **já** como único HOME, `am force-stop` é seguido de reabertura imediata pelo
sistema; o `am start` seguinte cai na instância reaberta (`Warning: Activity not started, intent
has been delivered to currently running top-most instance`) e os extras são ignorados por desenho
(falha fechada). Por isso a receita configura os extras **antes** de desativar o launcher de
fábrica — documentado em `docs/install-oficinadiag.md` passo 6.

Extras confiáveis reconfirmados nesta build em ambos os emuladores: arranque a frio com
`--ez skip true` e `--es lang pt` honrado pelo shell adb (sem «delivered to running instance»),
assistente fecha-se e o idioma fica pt.

## 2. Capturas em pt-PT (com dados de exemplo)

| ficheiro | o que prova |
|---|---|
| `wizard-hello-pt.png` | assistente em pt, saudação rotativa `welcome_greetings` visível («Hoş Geldiniz»), «Vamos configurar o TV Bela.», **sem «by techgenius»** no fundo |
| `wizard-profile-pt.png` | «Crie o seu perfil», formal você («O seu nome…», «Proteja…») |
| `wizard-permissions-pt.png` | página de permissões reestruturada: «Configuração automática (recomendado)», «Configuração manual», «Avançado ›» — **nenhuma menção a ADB no caminho normal** |
| `wizard-advanced-adb-pt.png` | sub-ecrã Avançado: «Estes modos usam ADB (Android Debug Bridge). Escolha um apenas se souber para que serve.» — o acrónimo só aparece aqui |
| `settings-pt.png` | definições em pt; na barra lateral não há ADB fora de «Avançado» |
| `home-pt-porto-api28.png` | ecrã inicial em pt com dados de exemplo: «CLIMA — Porto 15° Chuva» (cidade manual), «JOGOS DE FUTEBOL — Portuguese Liga» com Rio Ave–Benfica, FC Famalicão–FC Porto, Sporting–Estoril (defeitos portugueses novos), «MAIS VISTOS», «NOTÍCIAS EM DIRETO» |
| `home-api24-after-recipe.png` | API 24 depois da receita completa: Home abre o TV Bela em pt, diálogo «Tornar o TV Bela o seu ecrã inicial?» em pt formal |

Nota de privacidade: as capturas usam a cidade meteorológica manual «Porto» para não expor a
localização real por IP da máquina de teste.

## 3. Pesquisa de cidades localizada

`https://geocoding-api.open-meteo.com/v1/search?count=3&language=pt&name=Lisbon` devolve
`"name":"Lisboa"` (não «Lisbon») — a pesquisa de cidades passa o idioma da interface e cai para
`en` se a língua não for suportada.

## 4. Verificações estáticas

- `python3 tools/check_pt_formal.py` → `pt-PT formal-você check passed.` (também corre no CI
  antes do build).
- `bash build.sh` compila sem erros nesta branch.
