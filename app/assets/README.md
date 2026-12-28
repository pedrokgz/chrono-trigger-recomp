# Assets do APK (nao versionados)

Coloque aqui os arquivos que serao embutidos no APK. Eles sao ignorados pelo Git.

```
app/assets/
  ptbr/Chrono Trigger (USA).sfc    # ROM traduzida para PT-BR (4.194.304 bytes)
  en/Chrono Trigger (USA).sfc      # ROM original em ingles  (4.194.304 bytes)
  saves/Chrono Trigger (USA).srm   # save SRAM (8.192 bytes) - opcional
```

- Use apenas ROMs obtidas legalmente (o repositorio nao distribui nenhuma).
- Se `saves/Chrono Trigger (USA).srm` nao existir, o script `scripts/build_apk.ps1`
  cria automaticamente um save vazio de 8.192 bytes (jogo comeca do zero).
- Na primeira execucao o app copia esses arquivos para a pasta interna do app;
  depois disso o progresso fica salvo apenas no aparelho.
