import { Router, type IRouter } from "express";
import healthRouter from "./health";
import serverSelectorRouter from "./server-selector";
import weeklyTopRouter from "./weekly-top";

const router: IRouter = Router();

router.use(healthRouter);
router.use(serverSelectorRouter);
router.use(weeklyTopRouter);

export default router;
