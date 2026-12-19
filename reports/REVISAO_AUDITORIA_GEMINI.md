# Revisão da auditoria do Gemini | Ligeirinho

**Decisão recomendada.** Iniciar o laboratório de iFood e inDrive sem alterar os leitores de Moto. Manter Carro em validação. A primeira BETA deve exibir a interpretação da oferta, sem tocar na tela, falar, registrar ganhos ou decidir corridas. Não há evidência de que seja necessário um segundo leitor inteiro para Carro.

## Resultados que reproduzi

Rodei as tarefas Gradle `testSideloadDebugUnitTest` e `testPlayDebugUnitTest` em modo offline, sem filtros de teste. Cada variante registrou 455 casos, 441 aprovados, sete falhas e sete ignorados. As falhas são as mesmas nas duas variantes. A execução de `node --test server/lambda/server.test.mjs tools/test_landing.mjs` passou nos 49 casos.

| Grupo | Evidência observada | Decisão antes de mudar o produto |
|---|---|---|
| Geografia, 2 falhas | Uma rua esperada dentro da área ficou fora. Um ponto esperado fora ficou incerto. | Priorizar a reprodução com geometria e regra de borda conhecidas. Verificar a decisão final antes de alterar limites. |
| Padrões e propostas, 3 falhas | Dois testes discordam dos padrões de instalação e R$/km. Outro esperava 1,10 e obteve 1,40. | Confirmar quais valores devem valer na instalação e após aplicar uma proposta. Não mudar padrões do motorista apenas para passar nos testes. |
| Trânsito, 1 falha | Resumo esperado de R$ 29,59/h e recebido de R$ 26,61/h líquidos. | Conferir se o teste e a tela usam a mesma base de custo. O valor recebido também está abaixo de R$ 30. |
| Cartão, 1 falha | Falha de contraste com a cor #330A0A à noite. | Testar a paleta do próprio Ligeirinho. Essa falha não mede o OCR da Uber no tema escuro. |

Os sete ignorados envolvem replays, arquivos ou verificações externas condicionais. Relatar separadamente cobertura local e verificações de campo. Os três testes anteriores da [matriz de suporte](MATRIZ_SUPORTE_BETA.md) eram específicos e não avaliavam a saúde da suíte inteira.

## Experimento adicional com 13 entradas sintéticas

Executei um teste temporário fora do código do app. O teste chamou `AppCaptureRouter.parseOrderedLines` com os dois módulos ligados, origem informada, tela de referência de 1.220 × 2.712, sem bitmap ou posições. As entradas variaram preço, número de trechos, título e texto do botão. Os achados abaixo são do interpretador de texto. A frequência desses formatos em ofertas reais permanece desconhecida.

| Entrada | Resultado | Interpretação |
|---|---|---|
| Uber e 99, 1 km até a origem + 2 km de viagem, “R$ 150” | R$ 1,50 nos dois leitores | A recuperação de vírgula em `RideOfferParser.recoverMissingDecimalPrice` pode transformar uma tarifa inteira legítima. Comparar com outras pistas do cartão e testar também OCR que realmente perdeu a vírgula. |
| Mesma entrada com “R$ 150,00” | R$ 150,00 | O separador faz diferença. Não há justificativa para mudar todas as tarifas altas. |
| UberX, uma parada, trechos de 1, 2 e 3 km, três endereços distintos | Reconheceu uma parada, retornou 3 km e o segundo endereço | O terceiro trecho ficou de fora. `UberCaptureModule.kt:1070–1076` usa os dois primeiros itens. Diferenciar percurso agregado de trechos individuais antes de somar. |
| 99, “Pop Negocia” e “Aceitar” | Não sinalizou negociação | A alternativa textual específica é “Moto Negocia”. |
| 99, “Pop Negocia” e “Aceitar por R$ 24,00” | Sinalizou negociação | O botão também identifica Negocia. A falha não é universal. |

## O que incorporar e o que revisar

- **Adotar os cinco campos de identificação.** Veículo, pacote observado, família visual, tipo de serviço e apresentação da oferta. A tela de lista não é um tipo de transporte. Preservar o pacote exato do Android e só agrupar variantes com evidência visual.
- **Começar com Kotlin e configurações locais.** O laboratório pode usar o simulador existente em `app/src/debug` com OCR de imagens reais, caixas de quatro coordenadas e comparação com resultados esperados. Validar com e sem origem informada. Adiar atualização remota.
- **Aproveitar o ajuste de escala do GigU como experimento.** Na versão 1.3.15, `CdgServices.G` e `dp0` também contêm a referência de 32 px, pesos 0,7 e 0,3 e limites de largura de 720 a 2.560 px. Medir acerto e latência antes de adotar.
- **Evitar conclusões absolutas.** O detector por pixels da Uber depende de contraste, mas o leitor tem alternativas por cabeçalho, preço, posição e nós acessíveis. Não se demonstrou perda total no escuro. A regra de comparação do GigU pode ocultar ofertas iguais, mas não foi reproduzida uma sequência real que demonstre perda inevitável.
- **Proteger a execução estável.** Verificar a janela antes da captura e de novo antes de publicar o resultado. Se a Uber ou a 99 assumir a tela, descartar o resultado pendente do módulo independente. Desconsiderar um quadro vazio isolado ao avaliar desaparecimento. Não prometer desligamento em 780 ms, pois o laço atual pode esperar 1.500 ms além do tempo de processamento.
- **Separar a expansão dentro do mesmo pacote.** A regra de suspender o piloto ao ver Uber ou 99 serve para iFood e inDrive. Para 99 Food, 99 Opções e Uber Delivery, exige-se outro caminho. Uma leitura vazia do módulo atual não basta para reconhecer a nova modalidade. Testar também se o leitor antigo classifica por engano uma entrega como passageiro antes que a BETA consiga observá-la.

## Sequência de trabalho

1. Preservar um conjunto de corridas Moto já conferidas e registrar as falhas atuais. Investigar geografia, tarifa e destino em alterações separadas.
2. Desenvolver o laboratório com exemplos positivos, telas sem oferta e sequências de desaparecimento, incluindo tema escuro e fonte grande. Só liberar observação no aparelho depois de comparar os resultados com o conjunto Moto.
3. Começar com iFood em janela própria. Depois validar o inDrive com dois cartões simultâneos. Tratar Carro com imagens reais e sem ações automáticas durante a validação.
4. Deixar modalidades de pacote compartilhado para depois de validar conflitos. Medir ofertas perdidas, leituras misturadas, falsos positivos e atraso adicional. Uma amostra sem erros não garante ausência de falhas em campo.

Nenhuma alteração de produção, instalação ou mudança de configuração do celular foi feita nesta revisão.
