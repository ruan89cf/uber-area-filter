# Comparação de OCR com a galeria do Motorola

**Recomendação** — manter a leitura original em Uber e 99. O adaptativo recuperou a vírgula em três telas da Uber, mas errou preços da 99 e levou mais tempo no emulador. Para experimentar, ative **Ajustes → OCR adaptativo (Uber e 99)**.

## Resultado em 384 imagens

Os dois leitores marcaram as mesmas 146 telas como oferta e as outras 238 como sem oferta. Não houve erro de execução. A concordância não mede a taxa real de acerto.

| Origem da captura | Imagens | Ofertas nos dois | Mediana original / adaptativo | P95 original / adaptativo |
|---|---:|---:|---:|---:|
| Uber Driver | 77 | 46 | 355 / 383 ms | 518 / 1.034 ms |
| 99 Motorista | 300 | 96 | 301 / 319 ms | 412 / 734 ms |
| Ligeirinho | 6 | 4 | — | — |
| iFood | 1 | 0 | — | — |

Sete capturas da 99 mostravam uma oferta da Uber sobre a tela. Os dois leitores reconheceram a Uber. A seleção manual de uma única plataforma poderia ocultar essas ofertas. A única tela do iFood era uma campanha de indicação.

## Divergências verificadas na imagem

| Amostra | Valor visível | Original | Adaptativo |
|---|---:|---:|---:|
| 99, captura interna | R$ 6,85 | R$ 6,85 | R$ 6,35 |
| 99_084 | R$ 8,80 | R$ 8,80 | R$ 8,30 |
| 99_023 | R$ 6,40 | R$ 6,40 | ausente |
| UBER_044, busca e viagem | 1,3 e 17,4 km | 13 e 174 km | 1,3 e 17,4 km |
| UBER_053, viagem | 1,4 km | 14 km | 1,4 km |
| UBER_059, viagem | 1,5 km | 15 km | 1,5 km |
| UBER_072, busca | 1,4 km | 1,4 km | 14 km |

Houve também diferenças em endereço (37 telas), nota (3) e minutos de busca (1). Não foi feita conferência manual completa desses campos. A mudança de escala pode alterar dígitos e separadores decimais reconhecidos pelo ML Kit. Não dá para atribuir todas as divergências a essa causa.

## Como foi medido

Laboratório Android de debug, emulador offline API 37, uma execução de cada leitor por imagem, em ordem alternada. Ambos receberam o mesmo bitmap e configuração com Uber e 99 ativas. O tempo inclui leitura, interpretação e eventual segunda passagem. O P95 indica o tempo em que 95% das leituras terminaram. São tempos do emulador.

O teste não reproduz janelas de acessibilidade ao vivo, toques ou o desempenho do Moto G86. A exclusão do próprio cartão BETA no serviço foi ajustada depois da comparação e requer validação ao vivo. A amostra não comprova o funcionamento em Carro ou nas plataformas BETA.

[Dados por imagem](comparacao_ocr_galeria.csv) — valores em centavos e metros, sem imagens, textos de endereços ou nomes de arquivos do celular. Campos vazios indicam dado não lido ou tela sem oferta.
