## --------------------------------------------------------

## compile
cd DistributedChat
javac -d out src/chat/*.java

## --------------------------------------------------------

## run node A on CLI (seed)
java -cp out chat.ChatNode 5000

## run node B on CLI (joins A via LAN IP)
java -cp out chat.ChatNode 5001 192.168.0.13 5000

## run node C on CLI (also joins A via same LAN IP)
java -cp out chat.ChatNode 5002 192.168.0.13 5000

## --------------------------------------------------------

## run node A on GUI (seed)
java -cp out chat.ChatGuiNode 5000

## run node B on GUI (joins A via LAN IP)
java -cp out chat.ChatGuiNode 5001 192.168.0.13 5000

## run node C on GUI (also joins A via same LAN IP)
java -cp out chat.ChatGuiNode 5002 192.168.0.13 5000

## --------------------------------------------------------
