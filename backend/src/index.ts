import "dotenv/config";
import { createApp, hashPassword } from "./app.js";

export { createApp, hashPassword };

const port = Number(process.env.PORT || "8080");
const app = createApp();

app.listen(port, () => {
  console.log(`KangleiSana BGMCloud API listening on :${port}`);
});
