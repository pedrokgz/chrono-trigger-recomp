# Chrono Trigger Mobile (Android)

![Chrono Trigger Mobile](docs/banner.png)

Aplicativo Android **independente** para jogar Chrono Trigger (SNES) com o core
**Snes9x 1.63 (libretro)** embutido: sem emulador externo, com menu em português,
dois idiomas de ROM (PT-BR e inglês), controles de toque, suporte a teclado/controle
e save automático.

![Menu do app](docs/screenshot-menu.png)

> **Aviso:** este repositório contém apenas o código-fonte do app (Java + JNI + scripts).
> Ele **não** inclui ROMs, save, APK compilado nem chave de assinatura. Para compilar,
> use ROMs obtidas legalmente. Chrono Trigger é marca e obra da Square Enix; o core
> Snes9x é distribuído sob a licença GPL pelo projeto original.

## Recursos

- Core Snes9x 1.63 (libretro) compilado para `arm64-v8a`, `armeabi-v7a` e `x86_64`
  (Android 7.0+ / API 24+).
- Renderização OpenGL ES 2.0 em proporção 4:3 com filtro nearest-neighbor e áudio
  estéreo a 32.040 Hz.
- Menu inicial em português com opção de jogar a ROM traduzida (PT-BR) ou a original
  em inglês; o mesmo save é compartilhado pelos dois idiomas.
- Save SRAM persistido automaticamente na pasta interna do app (a cada alteração,
  ao sair e ao colocar em segundo plano).
- Controles de toque:
  - **D-Pad** grande no canto inferior esquerdo, com 8 direções e histerese
    (diagonais seguras), zona morta central e captura de dedo um pouco além do círculo;
  - **A/B/X/Y** no canto inferior direito, com área de toque generosa e deslize
    entre botões;
  - **L/R**, **SELECT/START** na borda superior e **SAIR** (com confirmação) no canto
    superior direito;
  - multi-toque real (direção + botão ao mesmo tempo), destaque dourado ao pressionar
    e vibração leve.
- Teclado físico: `W A S D` (direções), `I` = X, `J` = Y, `K` = B, `L` = A,
  `Q` = L, `E` = R, `Espaço` = START, `Enter` = SELECT.
- Controle Bluetooth/USB no mapeamento padrão do Android (DPAD, A/B/X/Y, L1/R1,
  Start/Select).

## Estrutura

```
app/
  AndroidManifest.xml
  java/com/chronotrigger/mobile/   # MainActivity, GameActivity, GameView, PadView, Native
  jni/                             # wrapper JNI (ct_jni.c) que carrega libretro.so via dlopen
  res/                             # ícone adaptativo, banner/logo e cores
  assets/                          # (ignorado no Git) ROMs e save vao aqui
scripts/
  build_core.ps1                   # compila libretro.so (Snes9x) e libctnative.so (wrapper)
  build_apk.ps1                    # compila Java, empacota, alinha, assina e verifica o APK
docs/                              # logo, banner e screenshot usados no README
```

## Pre-requisitos (Windows)

- Windows 10/11 com PowerShell 5.1
- JDK 17 ou superior (testado com Eclipse Temurin 25)
- Android SDK com `platforms;android-34`, `build-tools;34.0.0` e `platform-tools`
- Android NDK r27 (`27.0.12077973`)
- Codigo-fonte do **Snes9x 1.63** (o diretorio `libretro`, contendo `jni/Android.mk`)
- ROMs do Chrono Trigger (SNES, 4.194.304 bytes):
  - `app/assets/ptbr/Chrono Trigger (USA).sfc` (traduzida para PT-BR)
  - `app/assets/en/Chrono Trigger (USA).sfc` (original em ingles)
  - opcional: `app/assets/saves/Chrono Trigger (USA).srm` (save SRAM de 8.192 bytes;
    se nao existir, o script de build cria um save vazio)

## Como compilar

### 1. Bibliotecas nativas

O `ndk-build` falha se o caminho do NDK, do core ou do projeto tiver espacos.
Se for o caso, crie junctions NTFS (executando como administrador, se necessario):

```bat
cmd /c mklink /J C:\ndk27 "C:\caminho com espacos\Android\Sdk\ndk\27.0.12077973"
cmd /c mklink /J C:\ctsrc "C:\caminho com espacos\snes9x\libretro"
```

Clona este repositorio em uma pasta sem espacos (ex.: `C:\dev\chrono-trigger-mobile`)
e rode:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build_core.ps1 -CoreSrc C:\ctsrc -Ndk C:\ndk27
```

Saida:

- `native\libs\<abi>\libretro.so` (core Snes9x, modulo `retro`)
- `native\jni_libs\<abi>\libctnative.so` (wrapper JNI `ct_jni.c`, que carrega o core
  com `dlopen("libretro.so")` + `dlsym`)

### 2. APK

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build_apk.ps1
```

Parametros opcionais: `-Jdk`, `-Sdk`, `-BuildTools`, `-Platform`, `-Keystore`,
`-KeystorePass`, `-KeyAlias`, `-VersionCode`, `-VersionName`.

O script:

1. compila recursos (`aapt2 compile/link`) e Java (`javac --release 8` + `d8`);
2. empacota `classes.dex`, assets (sempre com `/` nos caminhos) e as `.so` sem
   compressao em um ZIP unico;
3. alinha com `zipalign -p 4` e assina (v1+v2) com `keystore\ct-release.keystore`
   (criada automaticamente na primeira vez, com senha padrao `android`);
4. verifica a assinatura e gera `build\ChronoTrigger.apk`.

> **Guarde `keystore\ct-release.keystore` e a senha.** Ela nao vai para o Git
> (esta no `.gitignore`), mas e obrigatoria para assinar atualizacoes que instalam
> por cima do app sem perder os saves.

### 3. Instalar no aparelho

```powershell
adb install -r build\ChronoTrigger.apk
```

No celular, se o Android pedir, permita instalar de "fontes desconhecidas"; se o
Play Protect avisar que o app nao foi verificado, toque em "Mais detalhes" e
"Instalar assim mesmo" (o APK e assinado com chave propria, fora da Play Store).

## Detalhes tecnicos

- **Por que os assets nao usam `aapt2 -A`:** no Windows o `aapt2` grava os caminhos
  de asset com contrabarra (`assets\ptbr\...`), o que gera
  `FileNotFoundException` em tempo de execucao. Por isso o `build_apk.ps1` insere os
  assets manualmente no ZIP com `/`.
- **Carregamento do core:** o core e compilado como modulo `retro` com
  `-fvisibility=hidden` (link.T do Snes9x), exportando apenas os simbolos `retro_*`.
  O `libctnative.so` o carrega em tempo de execucao via `dlopen`/`dlsym`.
- **SRAM:** o core nao carrega SRAM automaticamente; `GameView` chama
  `getSram`/`setSram` apos `retro_init`, le o arquivo `files/saves/Chrono Trigger
  (USA).srm` e grava de volta (escrita atomica) quando o conteudo muda ou ao sair.
- **Textura:** o core entrega quadros 256x224 (RGB565) em uma textura 512x512; o
  shader aplica `uUvMax = (texW/512, texH/512)` para o quadro preencher a area 4:3.
- **Opcoes do core** (definidas em `ct_jni.c`): regiao automatica, aspecto 4:3,
  overscan ligado (corte para 256x224), high-res ligado, hires blend desligado,
  Blargg desligado, interpolacao gaussiana, todas as camadas e canais de audio.

## Solucao de problemas

| Sintoma | Causa / solucao |
| --- | --- |
| `FileNotFoundException: ptbr/...` | Caminhos de asset com contrabarra; use o `build_apk.ps1` deste repo. |
| Imagem do jogo em apenas um quadrante | Shader sem `uUvMax`; use o `GameView.java` deste repo. |
| APK nao instala por cima do anterior | Assinaturas diferentes: use a mesma keystore ou desinstale antes. |
| `ndk-build` reclama de espacos no caminho | Use junctions NTFS (secao 1) ou mova para `C:\...`. |
| `d8` falha com `NullPointerException` em classes anonimas | Use classes anonimas somente em lambda/metodos nomeados; o projeto ja evita esse caso. |

## Versionamento e publicacao

O `.gitignore` ja bloqueia ROMs/saves (`app/assets/`), bibliotecas e objetos
(`native/`, `build/`, `*.so`), APKs e keystores. Para publicar em um repositorio
vazio no GitHub:

```powershell
git init
git add .
git commit -m "Chrono Trigger Mobile: app Android com logo e controles de toque"
git branch -M main
git remote add origin https://github.com/SEU-USUARIO/chrono-trigger-mobile.git
git push -u origin main
```

## Creditos e licenca

- **Snes9x 1.63** (core libretro): projeto Snes9x, licenca GPL. O codigo do core
  nao e redistribuido aqui; compile a partir do fonte oficial.
- **Chrono Trigger**: (c) Square Enix. Todos os direitos sobre o jogo, personagens,
  textos, musica e arte pertencem aos seus detentores. Este repositorio nao contem
  nem distribui a ROM, a traducao ou qualquer material do jogo.
- **App, wrapper JNI, controles de toque e scripts**: codigo proprio deste projeto,
  disponibilizado como esta para uso pessoal e educacional.
