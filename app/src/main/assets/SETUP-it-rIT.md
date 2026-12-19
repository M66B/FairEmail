# Guida alla configurazione

Configurare FairEmail è semplice. Aggiungi almeno un account per ricevere le email e almeno un'identità se vuoi inviarle. Con i principali provider di posta, la configurazione rapida aggiunge un account e un'identità in un solo passaggio.

## Requisiti

È necessaria una connessione internet per configurare gli account e le identità.

## Configurazione rapida

Seleziona il tuo provider dalla lista o tocca *Altro provider*, inserisci i tuoi dati di accesso e infine tocca *Controlla*.

Funziona con la maggior parte dei provider di posta.

Se la configurazione rapida non funziona, dovrai impostare manualmente un account e un'identità: leggi le istruzioni qui sotto.

## Configura l'account - per ricevere le email

Per aggiungere un account, tocca *Configurazione manuale e opzioni dell'account*, poi *Account*, quindi il pulsante + in basso e infine IMAP (o POP3). Seleziona un provider dall'elenco, inserisci il nome utente, che è quasi sempre il tuo indirizzo email, e la tua password. Tocca *Controlla* per collegare FairEmail al server e recuperare l'elenco delle cartelle di posta. Controlla le cartelle di sistema selezionate, poi tocca *Salva* per aggiungere l'account.

I provider di posta sono migliaia: se il tuo non è nell'elenco, seleziona *Personalizzato*. Inserisci il nome del dominio, ad esempio *gmail.com*, e tocca *Scarica impostazioni*. Se il tuo provider supporta [auto-discovery](https://tools.ietf.org/html/rfc6186), FairEmail compilerà il nome dell'host e il numero di porta; altrimenti cerca le impostazioni più recenti sul sito del tuo provider. I parametri obbligatori sono: host IMAP, numero di porta e protocollo di crittografia (SSL/TLS o STARTTLS). Per maggiori informazioni, vedi [qui](https://github.com/M66B/FairEmail/blob/master/FAQ.md#authorizing-accounts).

## Configura l'identità - per inviare le email

Allo stesso modo, per aggiungere un'identità, tocca *Configurazione manuale e opzioni dell'account*, poi *Identità* e infine il pulsante + in basso. Inserisci il tuo nome, quello che vuoi che appaia ai destinatari come mittente, poi scegli un account a cui collegarlo. Tocca *Salva* per aggiungere l'identità.

Se l'account è stato configurato manualmente, probabilmente devi configurare a mano anche l'identità. Inserisci il nome del dominio, ad esempio *gmail.com*, e tocca *Scarica impostazioni*. Se il tuo provider supporta [auto-discovery](https://tools.ietf.org/html/rfc6186), FairEmail compilerà il nome dell'host e il numero di porta; altrimenti cerca le impostazioni più recenti sul sito del tuo provider. I parametri obbligatori sono: host SMTP, numero di porta e protocollo di crittografia (SSL/TLS o STARTTLS).

Per l'utilizzo degli alias, vedi [questa FAQ](https://github.com/M66B/FairEmail/blob/master/FAQ.md#FAQ9).

## Concedi le autorizzazioni - per accedere ai contatti

Se vuoi cercare gli indirizzi email, vedere le foto dei contatti e così via, devi autorizzare FairEmail a leggere le informazioni dei contatti. Basta toccare *Concedi* e poi *Consenti*.

## Disabilita le ottimizzazioni della batteria - per ricevere le email senza interruzioni

Nelle versioni recenti, per ridurre il consumo della batteria Android sospende le app quando lo schermo resta spento per un po'. Se vuoi ricevere le nuove email senza ritardi, disabilita le ottimizzazioni della batteria per FairEmail. Tocca *Gestisci* e segui le istruzioni.

## Domande o problemi

Se hai una domanda o un problema, [consulta questa pagina](https://github.com/M66B/FairEmail/blob/master/FAQ.md) per trovare aiuto.