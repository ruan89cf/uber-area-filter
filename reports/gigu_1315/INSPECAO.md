# GigU 1.3.15 no Moto G86 5G

**Resultado para o Ligeirinho** — iFood e inDrive já estavam instalados no aparelho. É possível identificar os dois sem alterar os leitores de Uber Moto e 99. A oportunidade mais concreta é definir como reconhecer uma oferta repetida em cada modalidade, especialmente quando a entrega não informa duração.

## O que foi observado no celular

O Android 17 informou versão 1.3.15, código 1315, do pacote `co.gigu.app`. A [análise anterior](../GIGU_DESCOBERTA.md) examinou a 1.3.5. O acesso foi por depuração sem fio. Nenhuma configuração foi alterada. Não foram abertas contas de motorista, ativados serviços ou enviados pedidos. A tela bloqueou automaticamente durante a inspeção.

### Plataformas

Em **Copiloto → Cálculo de Ganhos → Ajustes → Selecione seus aplicativos**, apareceram 10 opções. Só o iFood estava marcado.

| Grupo | Opções exibidas |
|---|---|
| Uber | Uber, Uber Moto e Uber Delivery |
| 99 | 99, 99 - Opções de Corridas e 99 - Food |
| Outros | InDrive, Urbano Norte, iFood e Keeta |

Fábrica 704, Lady Driver e Machine constam do enum BR também na 1.3.15, mas não apareceram nesta tela. A causa não foi determinada. Keeta e Urbano Norte apareceram mesmo sem os pacotes exatos de referência no celular. A lista ultrapassa os aplicativos instalados.

| Plataforma | Pacote retornado pelo Android |
|---|---|
| iFood | `br.com.ifood.driver.app` |
| inDrive | `sinet.startup.inDriver` |
| Uber | `com.ubercab.driver` |
| 99 | `com.app99.driver` |

O DEX do GigU contém a chave `sinet.startup.indriver` em minúsculas. Para inDrive, manter o identificador original ao consultar o Android e mapear a chave interna explicitamente. Não usar correspondência por trecho de nome.

[Ver a seleção de plataformas](apps.png) · [Ver o cartão](card.png) · [Ver as automações](automacoes.png)

### O que o botão Teste realmente mostrou

Com apenas iFood marcado, percorri sete exemplos consecutivos e um anterior ao primeiro. Todos tinham a marca Uber. Ao reabrir o teste, voltou o primeiro exemplo. O texto da primeira rua está presente no binário Flutter. O conjunto demonstra o cálculo e a apresentação do cartão. Não é evidência de OCR de uma tela externa nem de execução dos scripts de iFood.

No [exemplo de R$ 20,21](exemplo.png), o GigU soma 1,4 km de aproximação e 10,3 km de viagem. O total de 23 minutos inclui os 6 minutos até o embarque e os 17 da viagem. A divisão por 11,7 km resulta em **R$ 1,73/km** e a projeção para 60 minutos em **R$ 52,72/h**. O km apareceu amarelo e a hora e a nota de 4,92 verdes. O contorno ficou verde apesar do km abaixo da meta de R$ 1,80. Não se pode inferir apenas pelo contorno que todos os critérios passaram.

Recalculei as duas métricas nos [oito exemplos transcritos](exemplos.csv). Os 16 valores coincidiram com o cartão após arredondamento a duas casas. No CSV, zero paradas exibidas significa ausência de aviso. São exemplos demonstrativos da Uber, inadequados para validar a extração de entrega.

### Personalização e automações

- Quatro posições de métricas com opções de valor por km, hora, minuto, nota, lucro, lucro percentual e lucro por hora. A tela inclui tema, posição, paleta, opacidade, fonte e duração.
- Resumo por voz com seleção das categorias boa, média e ruim e ajuste de velocidade. Sons distintos por categoria.
- As automações visíveis eram print automático e mensagem ao passageiro. A explicação desta última diz que o texto é copiado para a área de transferência. Não vi opção de aceite ou recusa automática nessa página.
- A seção avançada mostrou notificação de texto fixa e botão flutuante. O menu interno “Testar Scripts” não apareceu nessa página.

## Como o serviço lê a tela

**Em execução.** O Android informou `CdgServices` habilitado e vinculado com capacidades 129, correspondentes à leitura de conteúdo da janela e captura de tela, sem a capacidade de despachar gestos. Os eventos registrados são mudança de estado, conteúdo e conjunto de janelas. O tempo de notificação informado foi 1.000 ms. Havia tarefas `cdg-ocr-1`, `cdg-ocr-2`, `cdg-sched-1`, `cdg-captures` e `cdg-cfg`. A permissão de sobreposição estava ativa. As tarefas existentes não demonstram que uma oferta foi processada.

**No APK instalado.** O fluxo em `wo0.a` procura janelas, reúne modalidades e pode consultar IDs de componentes via `lq0.A`. A chamada `d4.r` usa a captura de tela da acessibilidade. Em `CdgServices.u`, o leitor compara amostras visuais e pode descartar um quadro parecido. Em `CdgServices.b`, combina linhas, palavras de carregamento, regex e funções Lua para interpretar o resultado. Não foram obtidos os perfis ativos de regex ou os IDs de oferta de cada plataforma.

| Recurso inteiro do APK 1315 | Valor | Uso observado no código |
|---|---:|---|
| `cdg_read_cooldown_millis` | 1.000 ms | Atraso inicial e espera após cada execução da tarefa periódica |
| `cdg_read_app_cooldown_millis` | 7.000 ms | Janela temporal em verificações por app. Não equivale a ignorar qualquer nova oferta por 7 segundos |
| `cdg_frame_skip_force_refresh_millis` | 20.000 ms | Limite para reaproveitar a comparação visual antes de forçar nova análise nesse caminho |

Esses valores foram conferidos nos recursos e nas referências de `CdgServices.onCreate`, `o`, `u` e `b`. São parâmetros de implementação, não medições de latência. O Ligeirinho já varia a espera entre iterações e tem proteção em `OfferCycleGuard`. Manter seus tempos atuais.

### Diferença prática entre iFood e Keeta

Na versão 1315, `CdgServices.b` consulta o último resultado por pacote e compara campos positivos com uma função numérica. No trecho 0x0341–0x041f, o desvio por pacote em 0x03fe separa os casos abaixo. Quando os campos indicados coincidem, esse caminho pode encerrar o processamento antes de apresentar outro resultado.

| Perfis | Campos comparados para suprimir repetição |
|---|---|
| iFood e Uber Delivery | Valor, distância e duração |
| Keeta, 99 Food, DoorDash e Grubhub | Valor e distância |

É uma verificação após a leitura, distinta da comparação visual. Não define os campos obrigatórios para reconhecer uma primeira oferta. Na sequência, com custo por km configurado, o código calcula lucro estimado subtraindo do valor bruto a distância total multiplicada pelo custo por km. O percentual é o lucro dividido pelo bruto e multiplicado por 100, para valor bruto positivo.

## Testes indicados para uma extensão isolada

1. Usar iFood como primeiro leitor independente, com origem obrigatória e saída apenas informativa. Verificar o pacote real e os limites da janela no momento da captura. Não enviar o resultado a ações ou ao histórico de Uber e 99.
2. Testar duas entregas de mesmo valor e distância com lojas ou destinos diferentes. Usar identificador do cartão, contexto da rota e desaparecimento da oferta como evidência adicional para não ocultar uma chamada legítima.
3. Testar um cartão que começa sem tempo e recebe duração no quadro seguinte. Atualizar o mesmo cartão. Calcular R$/h somente quando a duração estiver legível e representar o percurso total.
4. Medir as leituras com telas negativas e uma sequência real anonimizada. Sem essa evidência continuam em aberto os IDs de interface, o formato dos campos, a precisão e a latência por plataforma.

**Rastreabilidade** — SHA-256 do APK base instalado `092A07F7512B66FA512456EA29ED068603D981FDE557C66C797E234C99816605`. As capturas anexas mostram apenas as telas de configuração e demonstração do GigU. Não houve mudança no código do Ligeirinho.
